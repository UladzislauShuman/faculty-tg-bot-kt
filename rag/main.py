import os
from pathlib import Path

# === НАСТРОЙКИ ===
OUTPUT_FILE = "project_dump.txt"
MAX_FILE_SIZE_KB = 300  # Пропускать файлы тяжелее 300 КБ

# Папки, которые полностью игнорируются (сюда можно дописать папку с доками для RAG, например "docs" или "data")
IGNORE_DIRS = {
    ".git", ".gradle", ".idea", ".vscode",
    "build", "target", "out", "bin",
    "node_modules", "__pycache__", "venv", ".venv",
    "gradle",
}

# Конкретные файлы, содержимое которых не нужно копировать
IGNORE_FILES = {
    OUTPUT_FILE,
    "gradlew",
    "gradlew.bat",
    ".DS_Store",
    ".env",
    ".env.local",
    ".env.prod",
}

# Расширения бинарных/медиа файлов (в дереве они будут видны, но их содержимое не попадёт в дамп)
BINARY_EXTENSIONS = {
    ".jar", ".class", ".war", ".ear",
    ".png", ".jpg", ".jpeg", ".gif", ".svg", ".ico", ".webp",
    ".pdf", ".doc", ".docx", ".xls", ".xlsx",
    ".zip", ".tar", ".gz", ".7z", ".rar",
    ".exe", ".dll", ".so", ".dylib",
    ".db", ".sqlite", ".sqlite3",
    ".onnx", ".pt", ".pth", ".bin", ".safetensors", ".gguf",
}

if "__file__" in globals():
    IGNORE_FILES.add(Path(__file__).name)


def build_tree(dir_path: Path, prefix: str = "") -> list[str]:
    lines = []
    try:
        entries = sorted(
            dir_path.iterdir(),
            key=lambda p: (not p.is_dir(), p.name.lower())
        )
    except PermissionError:
        return lines

    filtered = [
        e for e in entries
        if not (e.is_dir() and e.name in IGNORE_DIRS)
        and not (e.is_file() and e.name in {OUTPUT_FILE, ".DS_Store"})
    ]

    for index, entry in enumerate(filtered):
        is_last = index == len(filtered) - 1
        connector = "└── " if is_last else "├── "
        if entry.is_dir():
            lines.append(f"{prefix}{connector}{entry.name}/")
            extension = "    " if is_last else "│   "
            lines.extend(build_tree(entry, prefix + extension))
        else:
            lines.append(f"{prefix}{connector}{entry.name}")
    return lines


def is_text_file(file_path: Path) -> bool:
    if file_path.suffix.lower() in BINARY_EXTENSIONS:
        return False
    try:
        with open(file_path, "rb") as f:
            chunk = f.read(4096)
            if b"\x00" in chunk:
                return False
        chunk.decode("utf-8")
        return True
    except (UnicodeDecodeError, OSError):
        return False


def main():
    root = Path(".").resolve()
    tree_lines = [f"{root.name}/"] + build_tree(root)

    dumped_files = 0
    skipped_files = 0

    with open(OUTPUT_FILE, "w", encoding="utf-8") as out:
        out.write("=== СТРУКТУРА ПРОЕКТА ===\n")
        out.write("\n".join(tree_lines))
        out.write("\n\n=== СОДЕРЖИМОЕ ФАЙЛОВ ===\n")

        for current_root, dirs, filenames in os.walk(root):
            dirs[:] = sorted([d for d in dirs if d not in IGNORE_DIRS], key=str.lower)

            for fname in sorted(filenames, key=str.lower):
                fpath = Path(current_root) / fname
                rel_path = fpath.relative_to(root).as_posix()

                if fname in IGNORE_FILES:
                    continue

                size_bytes = fpath.stat().st_size
                if size_bytes > MAX_FILE_SIZE_KB * 1024:
                    out.write(f"\n{'=' * 80}\nFILE: {rel_path}\n{'=' * 80}\n")
                    out.write(f"[ПРОПУЩЕНО: файл слишком большой ({size_bytes // 1024} КБ)]\n")
                    skipped_files += 1
                    continue

                if not is_text_file(fpath):
                    out.write(f"\n{'=' * 80}\nFILE: {rel_path}\n{'=' * 80}\n")
                    out.write("[ПРОПУЩЕНО: бинарный файл]\n")
                    skipped_files += 1
                    continue

                try:
                    content = fpath.read_text(encoding="utf-8")
                    out.write(f"\n{'=' * 80}\nFILE: {rel_path}\n{'=' * 80}\n")
                    out.write(content)
                    if not content.endswith("\n"):
                        out.write("\n")
                    dumped_files += 1
                except Exception as e:
                    out.write(f"\n{'=' * 80}\nFILE: {rel_path}\n{'=' * 80}\n")
                    out.write(f"[ОШИБКА ЧТЕНИЯ: {e}]\n")
                    skipped_files += 1

    total_kb = Path(OUTPUT_FILE).stat().st_size / 1024
    print(f"Готово! Создан файл: {OUTPUT_FILE} ({total_kb:.1f} КБ)")
    print(f"Скопировано файлов: {dumped_files}, пропущено (бинарные/большие): {skipped_files}")


if __name__ == "__main__":
    main()
