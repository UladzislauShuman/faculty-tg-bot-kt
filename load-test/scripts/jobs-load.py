"""Независимая подача вопросов с заданной частотой и длительностью, затем ожидание доставки всех принятых вопросов."""
import argparse
import csv
import json
import os
import time
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime
from pathlib import Path
from threading import Lock, Semaphore
from urllib.error import HTTPError
from urllib.request import Request, urlopen

BASE = "http://127.0.0.1:" + os.environ.get("BOT_PORT", "8081")
STUB = "http://127.0.0.1:" + os.environ.get("STUB_PORT", "8089")
DEFAULT_RATE = 1000
DEFAULT_DURATION_SECONDS = 60
DRAIN_LIMIT = 900
REPORT_INTERVAL = 5
LLM_SAMPLE_INTERVAL = 1
MAX_IN_FLIGHT = 128
QUESTIONS = ("Когда проходит прием документов?", "Как поступить на ФПМИ?", "Какие специальности есть на факультете?")
STAGES = ("accepted", "prepared", "delivered")
DB_WAIT_TIMER = "hikaricp_connections_acquire_seconds"
DB_PENDING = "hikaricp_connections_pending"
PERSIST_TIMER = "bot_jobs_persist_seconds"
PROCESS_RETRIES = "bot_jobs_retried_total"


def submit(i, first_user):
    data = json.dumps({"userId": first_user + i, "text": QUESTIONS[i % len(QUESTIONS)]}).encode()
    request = Request(BASE + "/api/v1/load/jobs", data=data,
                      headers={"Content-Type": "application/json", "X-Api-Key": os.environ["LOAD_API_KEY"]})
    try:
        with urlopen(request, timeout=30) as response:
            return response.status
    except HTTPError as error:
        return error.code
    except OSError:
        return 0


def counters(timeout=10):
    values = Counter()
    with urlopen(BASE + "/actuator/prometheus", timeout=timeout) as response:
        for line in response.read().decode().splitlines():
            if not line.startswith(("bot_jobs_", DB_WAIT_TIMER, DB_PENDING)):
                continue
            metric, value, *_ = line.split()
            if "{" in metric:
                name, labels = metric.split("{", 1)
            else:
                name, labels = metric, ""
            if name == "bot_jobs_failed_total":
                name += "_delivery" if 'stage="deliver"' in labels else "_process"
            values[name] += float(value)
    return values


def mean_ms(counters, timer):
    count = counters[timer + "_count"]
    return round(1000 * counters[timer + "_sum"] / count, 3) if count > 0 else None


def peak_db_pending(peak, snapshot):
    pending = snapshot.get(DB_PENDING)
    return max(peak or 0, int(pending)) if pending is not None else peak


def llm_arrivals(timeout=2):
    with urlopen(STUB + "/actuator/prometheus", timeout=timeout) as response:
        total = sum(float(line.split()[1]) for line in response.read().decode().splitlines()
                    if line.startswith("stub_chat_received_total{"))
    return time.monotonic(), int(total)


def sample_llm(writer, start, previous):
    try:
        now, total = llm_arrivals()
    except OSError as error:
        log(f"Не удалось получить счётчик входящих LLM-вызовов ({error})")
        return previous, False
    before, old_total, generation = previous
    elapsed = now - before
    arrived = total - old_total
    if arrived < 0:
        log("Заглушка сбросила счётчик входящих LLM-вызовов")
        return (now, total, generation + 1), True
    rate = round(arrived / elapsed, 3)
    writer.writerow([round(now - start, 3), round(elapsed, 3), arrived, rate])
    return (now, total, generation), True


def offer(pool, futures, lock, start, rate, duration, first_user):
    slots = Semaphore(MAX_IN_FLIGHT)
    for i in range(rate * duration):
        time.sleep(max(0, start + i / rate - time.monotonic()))
        future = None
        if time.monotonic() < start + duration and slots.acquire(blocking=False):
            future = pool.submit(submit, i, first_user)
            future.add_done_callback(lambda _: slots.release())
        with lock:
            futures.append(future)


def http_progress(futures, lock):
    with lock:
        snapshot = futures.copy()
    responses = Counter(future.result() for future in snapshot if future is not None and future.done())
    skipped = snapshot.count(None)
    sent = len(snapshot) - skipped
    return responses, sent, skipped


def finished_jobs(delta):
    return sum(delta[key] for key in ("bot_jobs_delivered_total", "bot_jobs_failure_notice_total",
                                     "bot_jobs_failed_total_delivery"))


def log(message):
    print(f"[{datetime.now():%H:%M:%S}] {message}", flush=True)


def report(progress, previous, phase, elapsed, delta, responses, sent, skipped, *, llm_sample):
    previous_elapsed, previous_delta, prior_llm = previous
    interval = elapsed - previous_elapsed
    stage_totals = [int(delta[f"bot_jobs_{stage}_total"]) for stage in STAGES]
    stage_rates = [
        round((total - previous_delta[f"bot_jobs_{stage}_total"]) / interval, 3)
        for stage, total in zip(STAGES, stage_totals)
    ]
    accepted, prepared, delivered = stage_totals
    accepted_rps, prepared_rps, delivered_rps = stage_rates
    pending = accepted - int(finished_jobs(delta))
    interval_delta = delta - previous_delta
    llm_count = llm_rate = None
    if llm_sample and prior_llm and llm_sample[2] == prior_llm[2]:
        llm_count = llm_sample[1] - prior_llm[1]
        llm_rate = round(llm_count / (llm_sample[0] - prior_llm[0]), 3)
    csv.writer(progress).writerow([
        phase, round(elapsed, 3), round(interval, 3), *stage_totals, *stage_rates, pending,
        mean_ms(interval_delta, PERSIST_TIMER), mean_ms(interval_delta, DB_WAIT_TIMER), delta.get(DB_PENDING),
        int(delta[PROCESS_RETRIES]), llm_count, llm_rate,
    ])
    progress.flush()
    http = ", ".join(f"{code or 'сбой соединения/таймаут'}={count}" for code, count in sorted(responses.items()))
    llm = f"{llm_count} ({llm_rate:.2f}/с)" if llm_rate is not None else "нет замера"
    log(f"{phase}, {elapsed:.1f} с | за {interval:.1f} с: "
        f"принято {int(interval_delta['bot_jobs_accepted_total'])} ({accepted_rps:.2f}/с) → "
        f"вызовов получила LLM: {llm} → "
        f"подготовлено {int(interval_delta['bot_jobs_prepared_total'])} ({prepared_rps:.2f}/с) → "
        f"доставлено {int(interval_delta['bot_jobs_delivered_total'])} ({delivered_rps:.2f}/с) | "
        f"остаток {pending} | всего отправлено HTTP {sent}, в работе у клиента {sent - sum(responses.values())}, "
        f"пропущено генератором {skipped}, статусы {http or '—'}, повторы обработки {int(delta[PROCESS_RETRIES])}, "
        f"сбои доставки {int(delta['bot_jobs_failed_total_delivery'])}")
    return elapsed, delta, llm_sample


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--rate", type=int, default=DEFAULT_RATE, help="запросов в секунду")
    parser.add_argument("--duration-seconds", type=int, default=DEFAULT_DURATION_SECONDS, help="длительность подачи в секундах")
    args = parser.parse_args()
    duration = args.duration_seconds
    if duration <= 0:
        parser.error("--duration-seconds должен быть больше нуля")
    if args.rate <= 0:
        parser.error("--rate должен быть больше нуля")
    planned = args.rate * duration
    directory = Path("../out/load") / datetime.now().strftime("%Y-%m-%d_%H-%M-%S-jobs")
    directory.mkdir(parents=True)
    initial = counters()
    db_pending_peak = peak_db_pending(None, initial)
    initial.pop(DB_PENDING, None)
    previous_llm = (*llm_arrivals(), 0)
    progress_path = directory / "progress.csv"
    log(f"Подача {args.rate} запросов/с × {duration} с = {planned} запросов; отчёт каждые {REPORT_INTERVAL} с в {progress_path}")
    start = time.monotonic()
    first_user = time.time_ns() // 1000
    futures = []
    lock = Lock()
    previous = (0, Counter(), previous_llm)
    with progress_path.open("w", newline="") as progress, \
            (directory / "llm-arrivals.csv").open("w", newline="", buffering=1) as arrivals, \
            ThreadPoolExecutor(max_workers=MAX_IN_FLIGHT) as pool, ThreadPoolExecutor(max_workers=1) as feeder:
        llm_writer = csv.writer(arrivals)
        llm_writer.writerow(["elapsed_seconds", "interval_seconds", "received", "received_rps"])
        csv.writer(progress).writerow(["phase", "elapsed_seconds", "interval_seconds", *STAGES,
                                       *(f"{stage}_rps" for stage in STAGES), "pending",
                                       "mean_persist_ms", "mean_db_acquire_ms", "db_pending", "processing_retries", "llm_received_interval", "llm_received_rps"])
        offered = feeder.submit(offer, pool, futures, lock, start, args.rate, duration, first_user)
        next_sample = start + LLM_SAMPLE_INTERVAL
        next_report = start + REPORT_INTERVAL
        while next_sample < start + duration:
            time.sleep(max(0, next_sample - time.monotonic()))
            if time.monotonic() >= start + duration:
                break
            previous_llm, measured = sample_llm(llm_writer, start, previous_llm)
            now = time.monotonic()
            next_sample = now + LLM_SAMPLE_INTERVAL
            if now < next_report or now >= start + duration:
                continue
            next_report = now + REPORT_INTERVAL
            try:
                sample = counters(timeout=2)
            except OSError as error:
                next_sample = time.monotonic() + LLM_SAMPLE_INTERVAL
                log(f"Подача: не удалось получить промежуточные метрики ({error})")
                continue
            sample.subtract(initial)
            db_pending_peak = peak_db_pending(db_pending_peak, sample)
            previous = report(progress, previous, "Подача", time.monotonic() - start, sample, *http_progress(futures, lock), llm_sample=previous_llm if measured else None)
            next_report = start + previous[0] + REPORT_INTERVAL
            next_sample = time.monotonic() + LLM_SAMPLE_INTERVAL
        time.sleep(max(0, start + duration - time.monotonic()))
        previous_llm, measured = sample_llm(llm_writer, start, previous_llm)
        window = counters()
        window_seconds = time.monotonic() - start
        window.subtract(initial)
        db_pending_peak = peak_db_pending(db_pending_peak, window)
        offered.result()
        previous = report(progress, previous, "Подача завершена", window_seconds, window, *http_progress(futures, lock), llm_sample=previous_llm if measured else None)
        input_summary = dict(
            target_rps=args.rate, duration_seconds=duration, planned_requests=planned,
            measured_seconds=round(window_seconds, 3), **{stage: int(window[f"bot_jobs_{stage}_total"]) for stage in STAGES},
            accepted_rps=round(window["bot_jobs_accepted_total"] / window_seconds, 3),
            pending=int(window["bot_jobs_accepted_total"] - finished_jobs(window)),
        )
        (directory / "input.json").write_text(json.dumps(input_summary, indent=2))
        next_report = window_seconds + REPORT_INTERVAL
        while True:
            time.sleep(LLM_SAMPLE_INTERVAL)
            previous_llm, measured = sample_llm(llm_writer, start, previous_llm)
            responses, sent, skipped = http_progress(futures, lock)
            delta = counters()
            delta.subtract(initial)
            db_pending_peak = peak_db_pending(db_pending_peak, delta)
            elapsed = time.monotonic() - start
            accepted = int(delta["bot_jobs_accepted_total"])
            finished = int(finished_jobs(delta))
            done = sum(responses.values()) == sent and finished >= accepted
            if done or elapsed >= duration + DRAIN_LIMIT:
                report(progress, previous, "Итог", elapsed, delta, responses, sent, skipped, llm_sample=previous_llm if measured else None)
                break
            if elapsed >= next_report:
                previous = report(progress, previous, "Разбор очереди", elapsed, delta, responses, sent, skipped, llm_sample=previous_llm if measured else None)
                next_report = elapsed + REPORT_INTERVAL
    rows = []
    drain_seconds = elapsed - window_seconds
    for stage in STAGES:
        key = f"bot_jobs_{stage}_total"
        drained = delta[key] - window[key]
        rows.append([stage, int(window[key]), round(window[key] / window_seconds, 3),
                     int(delta[key]), round(delta[key] / elapsed, 3), int(drained), round(drained / drain_seconds, 3) if drain_seconds else 0])
    with (directory / "rates.csv").open("w") as out:
        writer = csv.writer(out)
        writer.writerow(["stage", "during_input", "input_rps", "with_drain", "overall_rps", "during_drain", "drain_rps"])
        writer.writerows(rows)
    count = delta["bot_jobs_latency_seconds_count"]
    result = dict(input_window=input_summary, target_rps=args.rate, planned_requests=planned, sent_requests=sent, skipped_requests=skipped,
                  http=dict(responses), elapsed_seconds=elapsed, drain_seconds=drain_seconds,
                  pending=accepted-finished, processing_failures=delta["bot_jobs_failed_total_process"],
                  delivery_failures=delta["bot_jobs_failed_total_delivery"], processing_retries=int(delta[PROCESS_RETRIES]),
                  persist_attempts=int(delta[PERSIST_TIMER + "_count"]), mean_persist_ms=mean_ms(delta, PERSIST_TIMER),
                  mean_db_acquire_ms=mean_ms(delta, DB_WAIT_TIMER), sampled_peak_db_pending=db_pending_peak,
                  mean_delivery_seconds=delta["bot_jobs_latency_seconds_sum"]/count if count else None)
    (directory / "summary.json").write_text(json.dumps(result, indent=2))
    print(directory, rows, result, sep="\n")
    if (responses[202] != planned or sum(responses.values()) != sent or accepted != responses[202]
            or finished != accepted or delta["bot_jobs_prepared_total"] != accepted or delta["bot_jobs_delivered_total"] != accepted):
        log("Часть запланированных запросов не получила ответ. Итоговые метрики сохранены.")
        raise SystemExit(1)


if __name__ == "__main__":
    main()
