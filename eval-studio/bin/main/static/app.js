// Студия прогонов: одна страница без сборки. Маршруты по адресу после «#»: прогоны, прогон, вопрос, новая очередь, сравнение.
// Данные — из API студии (/api/…); вся логика подсчёта на сервере, здесь только показ и ввод.

'use strict';

const app = document.getElementById('app');
const state = { metrics: [], defaults: null, parameters: null, qaSets: null, runs: [], timer: null, queue: [] };

// ---------- Общие помощники ----------

/** Запрос к API студии: JSON туда и обратно, ошибка с текстом сервера. */
async function api(path, options = {}) {
  const response = await fetch(path, {
    headers: { 'Content-Type': 'application/json' },
    ...options,
    body: options.body !== undefined ? JSON.stringify(options.body) : undefined,
  });
  const text = await response.text();
  if (!response.ok) {
    let message = text;
    try { message = JSON.parse(text).error || JSON.parse(text).message || text; } catch (_) { /* текст как есть */ }
    throw new Error(message || `HTTP ${response.status}`);
  }
  if (!text) return null;
  try { return JSON.parse(text); } catch (_) { return text; }
}

/** Экранирование текста для вставки в HTML. */
function esc(value) {
  return String(value ?? '').replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
}

/** Дата и время по-русски: «26.10 15:30». */
function when(iso, withYear = false) {
  if (!iso) return '—';
  const d = new Date(iso);
  const pad = n => String(n).padStart(2, '0');
  const date = `${pad(d.getDate())}.${pad(d.getMonth() + 1)}${withYear ? '.' + d.getFullYear() : ''}`;
  return `${date} ${pad(d.getHours())}:${pad(d.getMinutes())}`;
}

/** Длительность в секундах — «12 мин 5 с» или «1 ч 3 мин». */
function duration(seconds) {
  if (seconds === null || seconds === undefined || isNaN(seconds)) return '—';
  const s = Math.max(0, Math.round(seconds));
  if (s < 60) return `${s} с`;
  const m = Math.floor(s / 60);
  if (m < 60) return `${m} мин ${s % 60} с`;
  return `${Math.floor(m / 60)} ч ${m % 60} мин`;
}

function secondsBetween(a, b) { return a && b ? (new Date(b) - new Date(a)) / 1000 : null; }

function money(usd) { return usd === null || usd === undefined ? 'неизвестно' : `≈ ${usd.toFixed(usd < 0.1 ? 3 : 2)} $`; }

/** Значение метрики по единице из реестра. */
function formatMetric(def, value) {
  if (value === null || value === undefined) return '—';
  switch (def?.unit) {
    case 'percent': return `${(value * 100).toFixed(0)}%`;
    case 'seconds': return `${value.toFixed(1)} с`;
    case 'tokens': return Math.round(value).toLocaleString('ru-RU');
    default: return Number.isInteger(value) ? String(value) : value.toFixed(2);
  }
}

function metricDef(id) { return state.metrics.find(m => m.id === id); }

const STATUS = {
  QUEUED: ['в очереди', 'info'], RUNNING: ['идёт', 'warn'], FINISHED: ['готов', 'ok'], FAILED: ['сбой', 'bad'], CANCELLED: ['отменён', ''],
};
function statusPill(status) { const [t, c] = STATUS[status] || [status, '']; return `<span class="pill ${c}">${t}</span>`; }

const VERDICT = { PASS: ['верно', 'ok'], FAIL: ['неверно', 'bad'], UNKNOWN: ['не знаю', 'warn'] };
function verdictPill(v) { const [t, c] = VERDICT[v] || [v || '—', '']; return `<span class="pill ${c}">${esc(t)}</span>`; }

const GRADE = { CORRECT: 'верно', CORRECT_PLUS: 'верно+', PARTIAL: 'частично', WRONG: 'неверно', REFUSAL: 'отказ', UNKNOWN: 'не знаю' };

/** Кнопка «?» с пояснением метрики или термина. */
function helpButton(text) { return text ? `<button class="help" data-help="${esc(text)}" title="Что это значит">?</button>` : ''; }

/** Показывает и прячет подсказки по кнопкам «?». */
document.addEventListener('click', event => {
  document.querySelectorAll('.tip').forEach(t => t.remove());
  const button = event.target.closest('.help');
  if (!button) return;
  event.stopPropagation();
  const tip = document.createElement('div');
  tip.className = 'tip';
  tip.textContent = button.dataset.help;
  document.body.appendChild(tip);
  const r = button.getBoundingClientRect();
  tip.style.left = `${Math.min(window.scrollX + r.left, window.scrollX + window.innerWidth - 400)}px`;
  tip.style.top = `${window.scrollY + r.bottom + 6}px`;
});

function openModal(html) {
  document.getElementById('modal-body').innerHTML = html;
  document.getElementById('modal').classList.remove('hidden');
}
function closeModal() { document.getElementById('modal').classList.add('hidden'); }
document.querySelector('.modal-close').addEventListener('click', closeModal);
document.getElementById('modal').addEventListener('click', e => { if (e.target.id === 'modal') closeModal(); });

/** Автообновление страницы, пока идёт прогон. */
function autoRefresh(fn, seconds = 5) {
  clearInterval(state.timer);
  state.timer = setInterval(fn, seconds * 1000);
}

/** Плашка «идёт прогон …» в шапке. */
async function updateRunningBadge() {
  try {
    const d = await api('/api/defaults');
    state.defaults = d;
    document.getElementById('running').innerHTML = d.running
      ? `<a href="#/runs/${encodeURIComponent(d.running)}"><span class="pill warn">идёт прогон</span> ${esc(d.running)}</a>` : '';
  } catch (_) { /* студия перезапускается */ }
}
setInterval(updateRunningBadge, 10000);

// ---------- Маршруты ----------

async function route() {
  clearInterval(state.timer);
  closeModal();
  const hash = location.hash || '#/runs';
  const parts = hash.slice(2).split('?')[0].split('/').map(decodeURIComponent);
  const query = new URLSearchParams(hash.split('?')[1] || '');
  document.querySelectorAll('[data-nav]').forEach(a => a.classList.toggle('active', a.dataset.nav === parts[0]));
  try {
    if (!state.metrics.length) state.metrics = await api('/api/metrics');
    if (!state.defaults) await updateRunningBadge();
    if (parts[0] === 'runs' && parts[1] && parts[2] === 'q') return await questionPage(parts[1], Number(parts[3]));
    if (parts[0] === 'runs' && parts[1]) return await runPage(parts[1]);
    if (parts[0] === 'new') return await newQueuePage();
    if (parts[0] === 'compare') return await comparePage(query.get('a'), query.get('b'));
    return await runsPage();
  } catch (e) {
    app.innerHTML = `<div class="card"><b>Ошибка:</b> ${esc(e.message)}</div>`;
  }
}
window.addEventListener('hashchange', route);

// ---------- Список прогонов ----------

const LIST_METRICS = ['correct', 'faithful', 'no_info', 'failures', 'latency_p50'];
const TOP_N = 'bot.knowledge.reranker.top-n';

async function runsPage() {
  state.runs = await api('/api/runs');
  const runs = state.runs;
  const answerModels = [...new Set(runs.map(r => r.settings.models.answer))].sort();
  const judgeModels = [...new Set(runs.map(r => r.settings.models.judge))].sort();
  const keys = [...new Set(runs.flatMap(r => Object.keys(r.snapshot || {})))].sort();
  const saved = JSON.parse(sessionStorage.getItem('runFilters') || '{}');
  app.innerHTML = `
    <div class="row"><h1>Прогоны</h1><span class="muted">${runs.length}</span><span class="spacer"></span>
      <button id="compare-selected" disabled>Сравнить отмеченные</button>
      <a class="btn primary" href="#/new" style="color:#fff;background:var(--accent);border-color:var(--accent)">Новая очередь</a></div>
    <div class="card filters">
      <label class="field">Поиск по метке и заметке<input id="f-text" placeholder="например, qwen" value="${esc(saved.text || '')}"></label>
      <label class="field">Статус<select id="f-status"><option value="">все</option>${Object.entries(STATUS).map(([k, [t]]) => `<option value="${k}">${t}</option>`).join('')}</select></label>
      <label class="field">Модель ответа<select id="f-answer"><option value="">все</option>${answerModels.map(m => `<option>${esc(m)}</option>`).join('')}</select></label>
      <label class="field">Судья<select id="f-judge"><option value="">все</option>${judgeModels.map(m => `<option>${esc(m)}</option>`).join('')}</select></label>
      <label class="field">Параметр настроек ${helpButton('Фильтр по любому ключу application.yaml бота на момент прогона: например, bot.knowledge.reranker.top-n. У импортированных старых прогонов настроек нет.')}
        <input id="f-key" list="keys" placeholder="ключ" style="min-width:300px" value="${esc(saved.key || '')}"><datalist id="keys">${keys.map(k => `<option>${esc(k)}</option>`).join('')}</datalist></label>
      <label class="field">Значение<select id="f-value"><option value="">любое</option></select></label>
      <button id="f-reset">Сбросить</button>
    </div>
    <div class="card" style="padding:0;overflow:auto"><table>
      <thead><tr><th></th><th>Когда</th><th>Прогон</th><th>Статус</th>
        ${LIST_METRICS.map(id => `<th class="num">${esc(metricDef(id)?.name || id)} ${helpButton(metricDef(id)?.help)}</th>`).join('')}
        <th>Модели: ответ / судья</th><th class="num">Разделов</th><th class="num">Стоимость</th></tr></thead>
      <tbody id="runs-body"></tbody></table></div>`;
  const set = (id, v) => { if (v) document.getElementById(id).value = v; };
  set('f-status', saved.status); set('f-answer', saved.answer); set('f-judge', saved.judge);
  const refillValues = () => {
    const key = document.getElementById('f-key').value;
    const values = [...new Set(runs.map(r => (r.snapshot || {})[key]).filter(v => v !== undefined))].sort();
    document.getElementById('f-value').innerHTML = `<option value="">любое</option>${values.map(v => `<option>${esc(v)}</option>`).join('')}`;
  };
  refillValues();
  set('f-value', saved.value);
  const render = () => {
    const f = {
      text: document.getElementById('f-text').value.toLowerCase(), status: document.getElementById('f-status').value,
      answer: document.getElementById('f-answer').value, judge: document.getElementById('f-judge').value,
      key: document.getElementById('f-key').value, value: document.getElementById('f-value').value,
    };
    sessionStorage.setItem('runFilters', JSON.stringify(f));
    const visible = runs.filter(r =>
      (!f.text || `${r.settings.label} ${r.settings.note} ${r.id}`.toLowerCase().includes(f.text))
      && (!f.status || r.status === f.status)
      && (!f.answer || r.settings.models.answer === f.answer)
      && (!f.judge || r.settings.models.judge === f.judge)
      && (!f.key || (r.snapshot || {})[f.key] !== undefined)
      && (!f.value || (r.snapshot || {})[f.key] === f.value));
    document.getElementById('runs-body').innerHTML = visible.map(r => {
      const runningStage = r.stages.find(s => s.status === 'RUNNING');
      const progress = runningStage ? ` <span class="small muted">${esc(runningStage.kind && stageTitle(runningStage.kind))}${runningStage.total ? ` ${runningStage.done}/${runningStage.total}` : ''}</span>` : '';
      return `<tr class="click" data-id="${esc(r.id)}">
        <td><input type="checkbox" class="pick" data-id="${esc(r.id)}"></td>
        <td class="small">${when(r.createdAt, true)}</td>
        <td><b>${esc(r.settings.label)}</b>${r.imported ? ' <span class="pill">импорт</span>' : ''}<div class="small muted clamp">${esc(r.settings.note || '')}</div></td>
        <td>${statusPill(r.status)}${progress}</td>
        ${LIST_METRICS.map(id => `<td class="num">${formatMetric(metricDef(id), r.metrics[id])}</td>`).join('')}
        <td class="small">${esc(r.settings.models.answer)}<br><span class="muted">${esc(r.settings.models.judge)}</span></td>
        <td class="num">${esc((r.snapshot || {})[TOP_N] || '—')}</td>
        <td class="num small">${r.status === 'FINISHED' ? (r.cost.tokensIn ? money(r.cost.actualUsd) : '—') : money(r.cost.estimatedUsd)}</td></tr>`;
    }).join('') || `<tr><td colspan="12" class="muted">Нет прогонов под фильтр.</td></tr>`;
    document.querySelectorAll('#runs-body tr.click').forEach(tr => tr.addEventListener('click', e => {
      if (e.target.classList.contains('pick')) return;
      location.hash = `#/runs/${encodeURIComponent(tr.dataset.id)}`;
    }));
    document.querySelectorAll('.pick').forEach(c => c.addEventListener('change', () => {
      document.getElementById('compare-selected').disabled = document.querySelectorAll('.pick:checked').length !== 2;
    }));
  };
  ['f-text', 'f-status', 'f-answer', 'f-judge', 'f-value'].forEach(id => document.getElementById(id).addEventListener('input', render));
  document.getElementById('f-key').addEventListener('change', () => { refillValues(); render(); });
  document.getElementById('f-reset').addEventListener('click', () => { sessionStorage.removeItem('runFilters'); runsPage(); });
  document.getElementById('compare-selected').addEventListener('click', () => {
    const [a, b] = [...document.querySelectorAll('.pick:checked')].map(c => c.dataset.id);
    location.hash = `#/compare?a=${encodeURIComponent(b)}&b=${encodeURIComponent(a)}`;
  });
  render();
  if (runs.some(r => r.status === 'RUNNING' || r.status === 'QUEUED')) autoRefresh(async () => { if ((location.hash || '#/runs').startsWith('#/runs') && !location.hash.slice(7)) runsPage(); }, 10);
}

const STAGE_TITLES = { PROBE: 'Проверка моделей', STACK: 'Запуск бота с настройками', COLLECT: 'Сбор ответов', JUDGE: 'Судья', SUMMARY: 'Сводка и метрики' };
function stageTitle(kind) { return STAGE_TITLES[kind] || kind; }

// ---------- Страница прогона ----------

async function runPage(id) {
  const run = await api(`/api/runs/${encodeURIComponent(id)}`);
  const questions = await api(`/api/runs/${encodeURIComponent(id)}/questions`);
  const active = run.status === 'RUNNING' || run.status === 'QUEUED';
  const total = secondsBetween(run.stages.map(s => s.startedAt).filter(Boolean).sort()[0], run.stages.map(s => s.finishedAt).filter(Boolean).sort().slice(-1)[0]);
  const groups = [...new Set(state.metrics.map(m => m.group))];
  app.innerHTML = `
    <div class="row"><a href="#/runs">← Прогоны</a></div>
    <div class="row" style="margin-top:8px"><h1>${esc(run.settings.label)}</h1>${statusPill(run.status)}${run.imported ? '<span class="pill">импорт</span>' : ''}
      <span class="spacer"></span>
      <span class="small muted" id="refreshed"></span>
      <button id="refresh">Обновить</button>
      ${active ? '<button class="danger" id="cancel">Остановить</button>' : ''}
      <button id="summarize" title="Пересчитать метрики по файлам прогона">Пересчитать итог</button>
      <a class="btn" href="#/compare?a=${encodeURIComponent(id)}">Сравнить с…</a></div>
    <div class="muted small mono">${esc(run.id)} · поставлен ${when(run.createdAt, true)}${total ? ` · шёл ${duration(total)}` : ''}${run.source ? ` · ${esc(run.source)}` : ''}</div>

    <div class="card" style="margin-top:12px">
      <div class="row"><b>Заметка</b><span class="spacer"></span><span class="small muted" id="note-status"></span><button id="note-save">Сохранить</button></div>
      <textarea id="note" placeholder="Зачем этот прогон, что проверяли, что вышло">${esc(run.settings.note)}</textarea>
    </div>

    ${run.stages.length ? `<h2>Этапы ${helpButton('Прогон идёт по этапам строго по порядку. Время «ожидается» — среднее по прошлым прогонам; «осталось» — оценка самой проверки по скорости вопросов. Журнал этапа — полный вывод команды.')}</h2>
      <div class="stages">${run.stages.map(stageRow).join('')}</div>` : ''}

    <h2>Метрики</h2>
    ${Object.keys(run.metrics).length ? groups.map(g => {
      const defs = state.metrics.filter(m => m.group === g);
      return `<h3>${esc(g)}</h3><div class="metrics">${defs.map(m => `<div class="metric"><div class="name">${esc(m.name)} ${helpButton(m.help)}</div><div class="value">${formatMetric(m, run.metrics[m.id])}</div></div>`).join('')}</div>`;
    }).join('') : '<p class="muted">Метрик пока нет: они появятся после этапа «Сводка».</p>'}

    <h2>Настройки</h2>
    <div class="card">
      <div class="grid">
        <div><div class="small muted">Модель ответа</div><b>${esc(run.settings.models.answer)}</b></div>
        <div><div class="small muted">Классификатор и переписывание</div><b>${esc(run.settings.models.fast)}</b></div>
        <div><div class="small muted">Судья</div><b>${esc(run.settings.models.judge)}</b></div>
        <div><div class="small muted">Параллельно</div><b>${run.settings.parallelism}</b></div>
        <div><div class="small muted">Резерв моделей</div><b>${run.settings.fallback ? 'да' : 'нет'}</b></div>
        <div><div class="small muted">Профиль</div><b>${esc(run.settings.profile || '—')}</b></div>
        <div><div class="small muted">Набор вопросов</div><b>${esc(run.settings.qaSet)}</b></div>
        <div><div class="small muted">Стоимость: оценка / по факту ${helpButton('Оценка — до запуска (см. пояснение ниже). По факту — токены бота по трассам ответов × цена модели ответа; судья в факт не входит: он свой расход не пишет.')}</div><b>${money(run.cost.estimatedUsd)} / ${run.status === 'FINISHED' ? money(run.cost.actualUsd) : '—'}</b></div>
        <div><div class="small muted">Токены бота: вход / выход</div><b>${run.cost.tokensIn.toLocaleString('ru-RU')} / ${run.cost.tokensOut.toLocaleString('ru-RU')}</b></div>
      </div>
      ${run.cost.estimateNote ? `<p class="small muted">${esc(run.cost.estimateNote)}</p>` : ''}
      <h3>Изменено относительно application.yaml</h3>
      ${Object.keys(run.settings.overrides).length ? `<table>${Object.entries(run.settings.overrides).map(([k, v]) => `<tr><td class="mono">${esc(k)}</td><td class="mono">${esc(v)}</td></tr>`).join('')}</table>` : '<p class="muted">Ничего: всё как в application.yaml.</p>'}
      ${Object.keys(run.snapshot || {}).length ? `<details><summary>Все настройки бота на момент прогона (${Object.keys(run.snapshot).length})</summary><div class="inner">
        <input id="snap-search" placeholder="поиск по ключу или значению" style="width:100%;margin:8px 0">
        <table id="snap">${Object.entries(run.snapshot).map(([k, v]) => `<tr><td class="mono">${esc(k)}</td><td class="mono">${esc(v)}</td></tr>`).join('')}</table></div></details>` : '<p class="muted small">Снимка настроек нет (импортированный прогон).</p>'}
    </div>

    <h2>Вопросы <span class="muted">${questions.length}</span></h2>
    ${questions.length ? questionsTable(id, questions) : '<p class="muted">Итога по вопросам пока нет.</p>'}`;

  document.getElementById('refreshed').textContent = `обновлено ${new Date().toLocaleTimeString('ru-RU')}`;
  document.getElementById('refresh').addEventListener('click', () => runPage(id));
  document.getElementById('cancel')?.addEventListener('click', async () => {
    if (!confirm('Остановить прогон?')) return;
    await api(`/api/runs/${encodeURIComponent(id)}/cancel`, { method: 'POST' });
    runPage(id);
  });
  document.getElementById('summarize').addEventListener('click', async () => { await api(`/api/runs/${encodeURIComponent(id)}/summarize`, { method: 'POST' }); runPage(id); });
  document.getElementById('note-save').addEventListener('click', async () => {
    await api(`/api/runs/${encodeURIComponent(id)}/note`, { method: 'PUT', body: { note: document.getElementById('note').value } });
    document.getElementById('note-status').textContent = 'сохранено';
  });
  document.getElementById('snap-search')?.addEventListener('input', e => {
    const q = e.target.value.toLowerCase();
    document.querySelectorAll('#snap tr').forEach(tr => { tr.style.display = tr.textContent.toLowerCase().includes(q) ? '' : 'none'; });
  });
  document.querySelectorAll('[data-log]').forEach(b => b.addEventListener('click', async () => {
    const text = await api(`/api/runs/${encodeURIComponent(id)}/log/${b.dataset.log}?lines=400`);
    openModal(`<h2>Журнал: ${esc(stageTitle(b.dataset.kind))}</h2><div class="text mono" style="max-height:70vh">${esc(text)}</div>`);
  }));
  bindQuestionsTable(id, questions);
  if (active) autoRefresh(() => { if (location.hash.startsWith(`#/runs/${encodeURIComponent(id)}`) && !location.hash.includes('/q/')) runPage(id); }, 5);
}

/** Строка этапа: состояние, время, прогресс, остаток, журнал. */
function stageRow(s) {
  const icons = { PENDING: '○', RUNNING: '◔', DONE: '✓', FAILED: '✕', SKIPPED: '–' };
  const elapsed = s.startedAt ? secondsBetween(s.startedAt, s.finishedAt || new Date().toISOString()) : null;
  let percent = 0;
  if (s.status === 'DONE') percent = 100;
  else if (s.total) percent = Math.round(100 * s.done / s.total);
  else if (s.status === 'RUNNING' && s.expectedSec) percent = Math.min(95, Math.round(100 * elapsed / s.expectedSec));
  const remaining = s.status === 'RUNNING'
    ? (s.remainingSec !== null && s.remainingSec !== undefined && s.total ? s.remainingSec : (s.expectedSec ? Math.max(0, s.expectedSec - elapsed) : null)) : null;
  const late = s.status === 'RUNNING' && s.expectedSec && elapsed > s.expectedSec * 2;
  return `<div class="stage">
    <div class="icon" style="color:${s.status === 'DONE' ? 'var(--ok)' : s.status === 'FAILED' ? 'var(--bad)' : 'var(--muted)'}">${icons[s.status] || '?'}</div>
    <div><b>${esc(stageTitle(s.kind))}</b><div class="small muted">${s.startedAt ? `начат ${when(s.startedAt)}` : 'не начат'}</div></div>
    <div><div class="bar ${s.status === 'DONE' ? 'done' : s.status === 'FAILED' ? 'failed' : ''}"><div style="width:${percent}%"></div></div>
      <div class="small muted">${s.total ? `${s.done} из ${s.total} · ` : ''}${percent}%${late ? ' · <span style="color:var(--warn)">идёт вдвое дольше обычного</span>' : ''}</div></div>
    <div class="times">${elapsed !== null ? `прошло ${duration(elapsed)}` : ''}${s.expectedSec ? `<br>ожидается ${duration(s.expectedSec)}` : ''}${remaining !== null ? `<br>осталось ≈ ${duration(remaining)}` : ''}</div>
    <div>${s.log ? `<button data-log="${esc(s.log.replace('.log', ''))}" data-kind="${esc(s.kind)}">Журнал</button>` : ''}</div>
    ${s.message && s.status === 'FAILED' ? `<div class="message">${esc(s.message)}</div>` : ''}
  </div>`;
}

const FAULT_HELP = 'поиск — нужного не было в найденных разделах; генерация — нужное было, но ответ неверен; сбой — бот не ответил.';

/** Таблица вопросов прогона с фильтрами. */
function questionsTable(runId, questions) {
  return `<div class="card filters" style="margin-bottom:8px">
      <div class="tabs" id="q-tabs">
        <button data-f="all" class="active">Все</button><button data-f="fail">Неверно</button><button data-f="pass">Верно</button>
        <button data-f="review">На просмотр</button><button data-f="failure">Сбои</button></div>
      <div class="tabs" id="q-kind"><button data-k="all" class="active">Все</button><button data-k="single">Одиночные</button><button data-k="dialog">Диалоги</button></div>
      <input id="q-text" placeholder="поиск по вопросу" class="grow">
    </div>
    <div class="card" style="padding:0;overflow:auto"><table>
      <thead><tr><th class="num">№</th><th>Диалог</th><th>Вопрос</th><th>Итог</th><th>Класс судьи</th><th>Причина ${helpButton(FAULT_HELP)}</th><th>Модель</th><th class="num">Время</th><th class="num">Токены</th></tr></thead>
      <tbody id="q-body"></tbody></table></div>`;
}

function bindQuestionsTable(runId, questions) {
  if (!questions.length) return;
  const f = { verdict: 'all', kind: 'all', text: '' };
  const render = () => {
    const rows = questions.filter(q =>
      (f.verdict === 'all' || (f.verdict === 'pass' && q.correct === 'PASS') || (f.verdict === 'fail' && q.correct !== 'PASS')
        || (f.verdict === 'review' && q.needsReview) || (f.verdict === 'failure' && q.fault === 'сбой'))
      && (f.kind === 'all' || (f.kind === 'single') === (q.scenario === null))
      && (!f.text || q.question.toLowerCase().includes(f.text)));
    document.getElementById('q-body').innerHTML = rows.map(q => `<tr class="click" data-q="${q.id}">
      <td class="num">${q.id}</td><td class="small">${q.scenario ? `${esc(q.scenario)} · шаг ${q.step + 1}` : '<span class="muted">одиночный</span>'}</td>
      <td>${esc(q.question)}</td><td>${verdictPill(q.correct)}${q.needsReview ? ' <span class="pill warn">просмотр</span>' : ''}</td>
      <td class="small">${esc(GRADE[q.grade] || q.grade || '—')}</td><td class="small">${esc(q.fault || '')}</td>
      <td class="small">${esc(q.model || '—')}</td><td class="num small">${q.elapsedMs ? duration(q.elapsedMs / 1000) : '—'}</td>
      <td class="num small">${q.tokensIn ? q.tokensIn.toLocaleString('ru-RU') : '—'}</td></tr>`).join('');
    document.querySelectorAll('#q-body tr').forEach(tr => tr.addEventListener('click', () => {
      location.hash = `#/runs/${encodeURIComponent(runId)}/q/${tr.dataset.q}`;
    }));
  };
  document.querySelectorAll('#q-tabs button').forEach(b => b.addEventListener('click', () => {
    document.querySelectorAll('#q-tabs button').forEach(x => x.classList.toggle('active', x === b)); f.verdict = b.dataset.f; render();
  }));
  document.querySelectorAll('#q-kind button').forEach(b => b.addEventListener('click', () => {
    document.querySelectorAll('#q-kind button').forEach(x => x.classList.toggle('active', x === b)); f.kind = b.dataset.k; render();
  }));
  document.getElementById('q-text').addEventListener('input', e => { f.text = e.target.value.toLowerCase(); render(); });
  render();
}

// ---------- Вопрос ----------

const ROLE = { CLASSIFIER: 'Классификатор ветки', REWRITER: 'Переписывание запроса', GENERATOR: 'Ответ по документам', CHAT: 'Общий ответ', SUMMARIZER: 'Сводка диалога', JUDGE: 'Судья' };

async function questionPage(runId, questionId) {
  const d = await api(`/api/runs/${encodeURIComponent(runId)}/questions/${questionId}`);
  const r = d.result || {};
  const a = d.answer;
  const j = d.judged || {};
  const passages = a?.passageTexts ? a.passageTexts.map((text, i) => ({ text, url: a.passageUrls[i] })) : [];
  const calls = a?.calls || [];
  app.innerHTML = `
    <div class="row"><a href="#/runs/${encodeURIComponent(runId)}">← Прогон</a>
      <span class="spacer"></span>
      ${questionId > 1 ? `<a class="btn" href="#/runs/${encodeURIComponent(runId)}/q/${questionId - 1}">← №${questionId - 1}</a>` : ''}
      <a class="btn" href="#/runs/${encodeURIComponent(runId)}/q/${questionId + 1}">№${questionId + 1} →</a></div>
    <div class="row" style="margin-top:8px"><h1>Вопрос №${questionId}</h1>${verdictPill(r.correct)}${r.needsReview ? '<span class="pill warn">на просмотр</span>' : ''}
      ${r.scenario ? `<span class="pill">${esc(r.scenario)} · шаг ${r.step + 1}</span>` : '<span class="pill">одиночный</span>'}</div>
    ${!a ? '<div class="notice">Тяжёлых данных прогона нет на этом компьютере (папка heavy/ не в git): видны только итоги.</div>' : ''}
    <div class="card">
      <h3>Вопрос</h3><div class="text">${esc(r.question || a?.question)}</div>
      ${a?.query && a.query !== a.question ? `<h3>Запрос после переписывания ${helpButton('Что ушло в поиск: вопрос с подставленными из диалога именами и темой.')}</h3><div class="text">${esc(a.query)}</div>` : ''}
      <h3>Ответ бота</h3><div class="text">${esc(a?.answer || j.answer || '—')}</div>
      <h3>Эталон</h3><div class="text">${esc(a?.reference || j.reference || '—')}</div>
    </div>
    <div class="card"><div class="grid">
      <div><div class="small muted">Итог ${helpButton(metricDef('correct')?.help)}</div>${verdictPill(r.correct)}</div>
      <div><div class="small muted">Класс судьи</div><b>${esc(GRADE[r.grade] || r.grade || '—')}</b></div>
      <div><div class="small muted">Без выдумки ${helpButton(metricDef('faithful')?.help)}</div>${verdictPill(r.faithful)}</div>
      <div><div class="small muted">По делу ${helpButton(metricDef('relevant')?.help)}</div>${verdictPill(r.relevant)}</div>
      <div><div class="small muted">Факты эталона в ответе ${helpButton('Доля точных фактов эталона (телефоны, числа, ссылки, фамилии), которые проверка кодом нашла в ответе.')}</div><b>${r.factsShare !== null && r.factsShare !== undefined ? Math.round(r.factsShare * 100) + '%' : '—'}</b>${r.factsMissing?.length ? `<div class="small">нет: ${esc(r.factsMissing.join(', '))}</div>` : ''}</div>
      <div><div class="small muted">Причина ${helpButton(FAULT_HELP)}</div><b>${esc(r.fault || '—')}</b></div>
      <div><div class="small muted">Ветка</div><b>${esc(a?.route || '—')}</b></div>
      <div><div class="small muted">Модель</div><b>${esc(a?.model || '—')}</b></div>
      <div><div class="small muted">Время: всего / поиск / реранкер / ответ</div><b>${a ? `${duration(a.elapsedMs / 1000)} / ${a.searchMs} / ${a.rerankMs} / ${a.generationMs} мс` : '—'}</b></div>
      <div><div class="small muted">Токены: вход / выход</div><b>${a ? `${a.tokensIn} / ${a.tokensOut}` : '—'}</b></div>
    </div></div>

    <h2>Найденные разделы <span class="muted">${passages.length}</span> ${helpButton('Разделы, которые увидела модель ответа, в порядке реранкера. Если нужного факта здесь нет — ошибка поиска.')}</h2>
    ${passages.map((p, i) => `<details><summary><b>${i + 1}.</b> <a href="${esc(p.url)}" target="_blank">${esc(p.url)}</a></summary><div class="inner"><div class="text">${esc(p.text)}</div></div></details>`).join('') || '<p class="muted">Нет.</p>'}

    ${a?.candidates?.length ? `<details><summary>Кандидаты поиска до отбора (${a.candidates.length}) ${helpButton('Все разделы, которые нашёл гибридный поиск, с оценкой реранкера. Отмеченные «в промпте» ушли модели.')}</summary><div class="inner"><table>
      <tr><th>Страница</th><th class="num">Оценка</th><th>В промпте</th></tr>
      ${a.candidates.map(c => { const [url, score, sel] = c.split('|'); return `<tr><td class="small"><a href="${esc(url)}" target="_blank">${esc(url)}</a></td><td class="num small">${score && score !== 'null' ? Number(score).toFixed(3) : '—'}</td><td>${sel === 'true' ? '✓' : ''}</td></tr>`; }).join('')}
    </table></div></details>` : ''}

    <h2>Промпты <span class="muted">${calls.length}</span> ${helpButton('Все вызовы моделей на этот вопрос: что ушло в модель целиком (системное сообщение, история, вопрос) и что она вернула. Есть только у прогонов из студии.')}</h2>
    ${calls.map(c => `<details><summary><b>${esc(ROLE[c.role] || c.role)}</b> · ${esc(c.model)} · токены ${c.tokensIn} / ${c.tokensOut}</summary><div class="inner">
      ${(c.messages || []).map(m => `<div class="msg-author">${esc(m.author)}</div><div class="text">${esc(m.content)}</div>`).join('')}
      <div class="msg-author">Ответ модели</div><div class="text">${esc(c.reply)}</div></div></details>`).join('') || '<p class="muted">Промптов нет: прогон старше записи промптов.</p>'}`;
}

// ---------- Новая очередь ----------

async function newQueuePage() {
  const d = state.defaults || await api('/api/defaults');
  if (!state.parameters) state.parameters = await api(`/api/parameters?profile=${encodeURIComponent(d.defaults.profile)}`);
  if (!state.qaSets) state.qaSets = await api('/api/qa-sets');
  if (!state.queue.length) state.queue = [blankRun(d.defaults)];
  renderQueue();
}

function blankRun(defaults, from) {
  return from ? JSON.parse(JSON.stringify({ ...from, label: from.label + ' копия' })) : {
    label: '', note: '', profile: defaults.profile,
    models: { answer: defaults.answerModel, fast: defaults.fastModel, judge: defaults.judgeModel },
    parallelism: defaults.parallelism, fallback: false, judge: true, overrides: {}, qaSet: 'eval/qa-set.yaml',
  };
}

function renderQueue() {
  const d = state.defaults.defaults;
  const params = state.parameters.filter(p => p.overridable);
  app.innerHTML = `
    <div class="row"><h1>Новая очередь</h1><span class="spacer"></span><span class="estimate" id="total-estimate"></span></div>
    <p class="muted">Прогоны идут строго по одному, в этом порядке. Пока идёт одна очередь, новая встаёт за ней. Настройки бота, которые здесь не трогаете, берутся из application.yaml.</p>
    <datalist id="model-list">${d.models.map(m => `<option>${esc(m)}</option>`).join('')}</datalist>
    <datalist id="param-list">${params.map(p => `<option value="${esc(p.key)}">${esc(p.description.slice(0, 120))}</option>`).join('')}</datalist>
    ${state.queue.map((r, i) => queueCard(r, i)).join('')}
    <div class="row"><button id="add-run">+ Добавить прогон</button><span class="spacer"></span><button class="primary" id="submit">Поставить в очередь</button></div>
    <p class="small muted" id="submit-status"></p>`;
  state.queue.forEach((_, i) => bindQueueCard(i));
  document.getElementById('add-run').addEventListener('click', () => { state.queue.push(blankRun(d, state.queue[state.queue.length - 1])); renderQueue(); });
  document.getElementById('submit').addEventListener('click', async () => {
    const status = document.getElementById('submit-status');
    try {
      const created = await api('/api/queue', { method: 'POST', body: state.queue });
      state.queue = [];
      status.textContent = `Поставлено: ${created.length}`;
      location.hash = '#/runs';
    } catch (e) { status.textContent = `Не поставлено: ${e.message}`; }
  });
  refreshEstimates();
}

function queueCard(r, i) {
  const paramInfo = key => state.parameters.find(p => p.key === key);
  return `<div class="card queue-card" data-i="${i}">
    <div class="row"><b>Прогон ${i + 1}</b><span class="spacer"></span><span class="estimate" id="est-${i}">оценка…</span>
      ${state.queue.length > 1 ? `<button class="danger" data-remove="${i}">Убрать</button>` : ''}</div>
    <div class="grid" style="margin-top:10px">
      <label class="field">Метка (часть имени папки)<input data-k="label" value="${esc(r.label)}" placeholder="например, top-n 5"></label>
      <label class="field">Модель ответа<input data-k="models.answer" list="model-list" value="${esc(r.models.answer)}"></label>
      <label class="field">Классификатор и переписывание<input data-k="models.fast" list="model-list" value="${esc(r.models.fast)}"></label>
      <label class="field">Судья ${helpButton('Лучше модель другой линейки или старше, чем модель ответа: судья своей модели завышает оценки. Сравнивать прогоны можно только с одним судьёй.')}<input data-k="models.judge" list="model-list" value="${esc(r.models.judge)}"></label>
      <label class="field">Набор вопросов ${helpButton('Полный набор — для замера качества. Короткий (smoke) — проверить, что прогон проходит целиком, за пару минут. Сравнивать прогоны можно только на одном наборе.')}
        <select data-k="qaSet">${state.qaSets.map(q => `<option value="${esc(q.path)}" ${q.path === r.qaSet ? 'selected' : ''}>${esc(q.path.replace('eval/', ''))} — ${q.questions} вопр.</option>`).join('')}</select></label>
      <label class="field">Вопросов параллельно ${helpButton('Сколько вопросов задаётся боту одновременно (шаги одного диалога всё равно идут по порядку). Бот обрабатывает не больше 4 сразу (bot.limits.queue.max-concurrent).')}<input data-k="parallelism" type="number" min="1" max="16" value="${r.parallelism}"></label>
    </div>
    <div class="row" style="margin-top:8px">
      <label class="check"><input type="checkbox" data-k="judge" ${r.judge ? 'checked' : ''}> оценивать судьёй</label>
      <label class="check"><input type="checkbox" data-k="fallback" ${r.fallback ? 'checked' : ''}> резерв моделей ${helpButton('Если у модели кончится пакет, бот перейдёт к следующей модели цепочки. Тогда часть ответов даст другая модель — это видно в столбце «Модель» у вопросов. Без резерва прогон остановится после 10 отказов подряд.')}</label>
    </div>
    <label class="field" style="margin-top:8px">Заметка<textarea data-k="note" placeholder="что проверяем">${esc(r.note)}</textarea></label>
    <h3>Изменить настройки бота ${helpButton('Любой ключ application.yaml бота. Подпись под ключом — комментарий из самого файла. Значение передаётся боту переменной окружения на время прогона.')}</h3>
    ${Object.entries(r.overrides).map(([k, v]) => `<div class="override"><input class="mono" data-ok="${esc(k)}" list="param-list" value="${esc(k)}"><input class="mono" data-ov="${esc(k)}" value="${esc(v)}"><button data-odel="${esc(k)}">×</button>
      <div class="desc">${esc(paramInfo(k)?.description || 'Нет такого ключа в application.yaml')}${paramInfo(k) ? ` · в файле: <span class="mono">${esc(paramInfo(k).value)}</span>` : ''}</div></div>`).join('')}
    <div class="override"><input class="mono" data-new list="param-list" placeholder="начните вводить ключ, например top-n"><span></span><button data-add>Добавить</button></div>
  </div>`;
}

function bindQueueCard(i) {
  const card = document.querySelector(`.queue-card[data-i="${i}"]`);
  const r = state.queue[i];
  card.querySelectorAll('[data-k]').forEach(input => input.addEventListener('change', () => {
    const key = input.dataset.k;
    const value = input.type === 'checkbox' ? input.checked : input.type === 'number' ? Number(input.value) : input.value;
    if (key.startsWith('models.')) r.models[key.split('.')[1]] = value; else r[key] = value;
    refreshEstimates();
  }));
  card.querySelectorAll('[data-ov]').forEach(input => input.addEventListener('change', () => { r.overrides[input.dataset.ov] = input.value; refreshEstimates(); }));
  card.querySelectorAll('[data-ok]').forEach(input => input.addEventListener('change', () => {
    const old = input.dataset.ok; const value = r.overrides[old]; delete r.overrides[old]; r.overrides[input.value.trim()] = value; renderQueue();
  }));
  card.querySelectorAll('[data-odel]').forEach(b => b.addEventListener('click', () => { delete r.overrides[b.dataset.odel]; renderQueue(); }));
  card.querySelector('[data-add]').addEventListener('click', () => {
    const key = card.querySelector('[data-new]').value.trim();
    if (!key) return;
    r.overrides[key] = state.parameters.find(p => p.key === key)?.value || '';
    renderQueue();
  });
  card.querySelector('[data-remove]')?.addEventListener('click', () => { state.queue.splice(i, 1); renderQueue(); });
}

let estimateTimer = null;
/** Оценка стоимости и времени каждого прогона и всей очереди (с задержкой, чтобы не дёргать сервер на каждую букву). */
function refreshEstimates() {
  clearTimeout(estimateTimer);
  estimateTimer = setTimeout(async () => {
    let usd = 0; let unknown = false; let seconds = 0;
    for (let i = 0; i < state.queue.length; i++) {
      const el = document.getElementById(`est-${i}`);
      try {
        const e = await api('/api/estimate', { method: 'POST', body: { ...state.queue[i], label: state.queue[i].label || 'оценка' } });
        if (e.usd === null) unknown = true; else usd += e.usd;
        seconds += e.seconds;
        if (el) el.innerHTML = `<b>${money(e.usd)}</b> · ${(e.tokensIn / 1e6).toFixed(2)} млн токенов · ≈ ${duration(e.seconds)} ${helpButton(e.notes.join('\n'))}`;
      } catch (err) { if (el) el.textContent = `оценки нет: ${err.message}`; }
    }
    const total = document.getElementById('total-estimate');
    if (total) total.innerHTML = `Вся очередь: <b>${unknown ? 'часть цен неизвестна, ' : ''}${money(usd)}</b> · ≈ ${duration(seconds)}`;
  }, 400);
}

// ---------- Сравнение ----------

async function comparePage(a, b) {
  const runs = state.runs.length ? state.runs : await api('/api/runs');
  state.runs = runs;
  const finished = runs.filter(r => Object.keys(r.metrics).length);
  const options = sel => finished.map(r => `<option value="${esc(r.id)}" ${r.id === sel ? 'selected' : ''}>${when(r.createdAt)} · ${esc(r.settings.label)}</option>`).join('');
  app.innerHTML = `
    <div class="row"><h1>Сравнение прогонов</h1></div>
    <div class="card row">
      <label class="field grow">Было (A)<select id="ca"><option value="">выберите</option>${options(a)}</select></label>
      <label class="field grow">Стало (B)<select id="cb"><option value="">выберите</option>${options(b)}</select></label>
    </div>
    <div id="compare-body"></div>`;
  const go = () => {
    const va = document.getElementById('ca').value; const vb = document.getElementById('cb').value;
    if (va && vb) location.hash = `#/compare?a=${encodeURIComponent(va)}&b=${encodeURIComponent(vb)}`;
  };
  document.getElementById('ca').addEventListener('change', go);
  document.getElementById('cb').addEventListener('change', go);
  if (!a || !b) return;
  const c = await api(`/api/runs/compare?a=${encodeURIComponent(a)}&b=${encodeURIComponent(b)}`);
  const ra = runs.find(r => r.id === a); const rb = runs.find(r => r.id === b);
  const row = m => {
    const def = metricDef(m.id); if (!def) return '';
    const delta = m.a !== null && m.b !== null && m.a !== undefined && m.b !== undefined ? m.b - m.a : null;
    const good = delta === null || def.better === 'none' || delta === 0 ? '' : (delta > 0) === (def.better === 'higher') ? 'diff-up' : 'diff-down';
    const shown = delta === null ? '—' : def.unit === 'percent' ? `${delta > 0 ? '+' : ''}${(delta * 100).toFixed(0)} п.п.` : `${delta > 0 ? '+' : ''}${formatMetric(def, Math.abs(delta)) === '—' ? '' : (delta < 0 ? '−' : '') + formatMetric(def, Math.abs(delta))}`;
    return `<tr><td>${esc(def.name)} ${helpButton(def.help)}</td><td class="num">${formatMetric(def, m.a)}</td><td class="num">${formatMetric(def, m.b)}</td><td class="num ${good}">${shown}</td></tr>`;
  };
  const link = (run, ids) => ids.map(q => `<a href="#/runs/${encodeURIComponent(run)}/q/${q}">${q}</a>`).join(', ') || '—';
  document.getElementById('compare-body').innerHTML = `
    ${!c.sameJudge ? '<div class="notice">Судьи разные: «Верно» сравнивать ненадёжно — разница может быть от судьи, а не от бота.</div>' : ''}
    <div class="card" style="padding:0"><table><thead><tr><th>Метрика</th><th class="num">A: ${esc(ra?.settings.label)}</th><th class="num">B: ${esc(rb?.settings.label)}</th><th class="num">Разница</th></tr></thead>
      <tbody>${state.metrics.map(def => row(c.metrics.find(m => m.id === def.id) || { id: def.id, a: null, b: null })).join('')}</tbody></table></div>
    <div class="card">
      <p>Общих вопросов: <b>${c.common}</b>. Потеряно (в A верно, в B нет): <b>${c.lost.length}</b>. Получено (в A неверно, в B верно): <b>${c.gained.length}</b>.</p>
      <p>χ² McNemar: <b>${c.chiSquare.toFixed(2)}</b> — ${c.chiSquare > 3.84 ? '<span class="diff-up">различие значимо</span>' : 'различие в пределах случайности'}
        ${helpButton('Тест McNemar смотрит только на вопросы, где прогоны разошлись (потеряно и получено). Если χ² больше 3,84, разница почти наверняка не случайна (уровень 5%). Шум между двумя одинаковыми прогонами у нас около ±1 п.п.')}</p>
      <h3>Потеряно</h3><p class="small">${link(b, c.lost)}</p>
      <h3>Получено</h3><p class="small">${link(b, c.gained)}</p>
    </div>`;
}

route();
