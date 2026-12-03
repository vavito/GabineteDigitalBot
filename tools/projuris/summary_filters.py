"""Pure filters shared by Projuris extraction and the daily summary."""
import unicodedata


def normalize_status(value):
    text = unicodedata.normalize("NFKD", value or "")
    return " ".join("".join(char for char in text if not unicodedata.combining(char)).casefold().split())


EXCLUDED_STATUSES = {"concluida com sucesso", "concluida sem sucesso"}
KNOWN_STATUSES = {"pendente", "em execucao", "a confirmar", "revisao", "concluida", "concluido"} | EXCLUDED_STATUSES


def extract_status(lines):
    for index, line in enumerate(lines[:-1]):
        if normalize_status(line).rstrip(":") in {"situacao", "status"}:
            return lines[index + 1].strip() or None
    return next((line for line in lines if normalize_status(line) in KNOWN_STATUSES), None)


def summary_tasks_on(tasks, day):
    return [task for task in tasks
            if normalize_status(task.get("situacao")) not in EXCLUDED_STATUSES
            and any((task.get(key) or "").split(" ")[0] == day for key in ("prevista", "fatal"))]
