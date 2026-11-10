"""Validate a Projuris ADV session using a dedicated Firefox profile."""

import argparse
from contextlib import contextmanager
import json
import os
import re
from datetime import date, datetime
from pathlib import Path
from zoneinfo import ZoneInfo
from urllib.parse import urlsplit

if os.getenv("PROJURIS_PYTHON"):
    from playwright.sync_api import TimeoutError as PlaywrightTimeout, sync_playwright
else:
    from invisible_playwright import InvisiblePlaywright
    from invisible_playwright._pw.sync_api import TimeoutError as PlaywrightTimeout


@contextmanager
def browser_context(headless, profile):
    if os.getenv("PROJURIS_PYTHON"):
        with sync_playwright() as playwright:
            context = playwright.firefox.launch_persistent_context(str(profile), headless=headless)
            try:
                yield context
            finally:
                context.close()
    else:
        with InvisiblePlaywright(headless=headless, profile_dir=profile) as context:
            yield context


APP = "https://app.projurisadv.com.br"
LOGIN = "https://login.projurisadv.com.br"


FILTERS = {
    "todas": "inputFiltroTodos",
    "atrasadas": "inputFiltroAtrasados",
    "hoje": "inputFiltroHoje",
    "futuras": "inputFiltroFuturos",
}

PROCESS_NUMBER = re.compile(
    r"PRO\.\d+\s*[-|]\s*\d{7}-\d{2}\.\d{4}\.\d\.\d{2}\.\d{4}"
)
SHORT_PROCESS_NUMBER = re.compile(r"PRO\.\d+")


def extract_process_number(row, rendered_text):
    candidates = [rendered_text]
    candidates.extend(row.evaluate("""row => {
        const nodes = Array.from(row.querySelectorAll('a, [title], [aria-label]'));
        return nodes.flatMap(node => [node.textContent, node.getAttribute('title'),
            node.getAttribute('aria-label'), node.getAttribute('href')]).filter(Boolean);
    }"""))
    full_matches = [match.group() for candidate in candidates for match in PROCESS_NUMBER.finditer(candidate)]
    if full_matches:
        return max(full_matches, key=len)
    short_matches = [match.group() for candidate in candidates for match in SHORT_PROCESS_NUMBER.finditer(candidate)]
    return max(short_matches, key=len) if short_matches else None


DETAIL_SECTIONS = ("Documentos", "Checklist", "Tarefas relacionadas", "Auditoria", "Comentários")


def read_task_detail(page, row, task_type):
    row.get_by_text(task_type, exact=True).first.click(timeout=8_000)
    heading = page.get_by_text("Detalhes da Tarefa", exact=True).last
    heading.wait_for(timeout=10_000)
    panel = heading.locator(
        "xpath=ancestor::*[.//*[normalize-space(text())='Comentários']][1]"
    )
    panel.wait_for(timeout=5_000)
    sections = {}
    for name in DETAIL_SECTIONS:
        label = panel.get_by_text(name, exact=True).last
        card = label.locator("xpath=ancestor::*[local-name()='adv-card-collapse-button'][1]")
        if not card.count():
            sections[name] = {"estado": "seção não localizada"}
            continue
        toggle = card.locator("button[aria-expanded]").first
        if not toggle.count():
            sections[name] = {"estado": "controle de expansão não localizado"}
            continue
        try:
            if toggle.get_attribute("aria-expanded", timeout=3_000) == "false":
                toggle.click(timeout=3_000)
            expanded = toggle.get_attribute("aria-expanded", timeout=3_000) == "true"
            sections[name] = {"estado": "aberta" if expanded else "conteúdo não confirmado"}
        except PlaywrightTimeout:
            sections[name] = {"estado": "tempo limite ao abrir"}
    # Capture rendered text, including newly added fields, but never HTML or form values.
    lines = panel.inner_text(timeout=5_000).splitlines()
    rendered = "\n".join(line.strip() for line in lines if line.strip())
    return {
        "painel": rendered[:9000],
        "truncado": len(rendered) > 9000,
        "secoes": sections,
    }


def read_tasks(page, task_filter, task_id=None, detail=False):
    if not page.locator("#visao-pessoal").is_checked():
        page.get_by_text("Pessoal", exact=True).click(timeout=10_000)
    control_id = FILTERS[task_filter]
    control = page.locator(f"#{control_id}")
    rows = page.locator('[id^="tarefa-"]:not(#tarefa-list)')
    empty = page.get_by_text(re.compile(r"^Voc[eê] n[aã]o possui tarefas pendentes(?:\b|\.)", re.I))
    if task_filter == "hoje" and "fr=HOJE" in urlsplit(page.url).query.split("&"):
        rows.first.or_(empty.first).first.wait_for(timeout=15_000)
        if empty.first.is_visible() and not rows.count():
            return []
    try:
        control.wait_for(state="attached", timeout=3_000)
    except PlaywrightTimeout:
        page.get_by_role("heading", name="Tarefas", exact=True, level=2).click(timeout=10_000)
        control.wait_for(state="attached", timeout=15_000)
    if not control.is_checked():
        page.locator(f'label[for="{control_id}"]').click(timeout=10_000)
        page.wait_for_timeout(2500)
    rows.first.or_(empty.first).first.wait_for(timeout=15_000)
    if empty.first.is_visible() and not rows.count():
        if control.count() and control.is_checked():
            return []
        if task_filter == "hoje" and "fr=HOJE" in urlsplit(page.url).query.split("&"):
            return []
        raise RuntimeError("Não foi possível confirmar o filtro da lista vazia.")
    # The dashboard loads additional rows as the last visible row approaches the viewport.
    for _ in range(20):
        if task_id and page.locator(f'[id="tarefa-{task_id}"]').count():
            break
        count = rows.count()
        rows.last.evaluate("row => row.scrollIntoView({behavior: 'smooth', block: 'end'})")
        page.wait_for_timeout(1000)
        for _ in range(6):
            page.mouse.wheel(0, 65)
            page.wait_for_timeout(160)
        try:
            page.wait_for_function(
                "count => document.querySelectorAll('[id^=tarefa-]:not(#tarefa-list)').length > count",
                arg=count,
                timeout=1800,
            )
        except PlaywrightTimeout:
            break
    result = []
    for row in rows.all():
        identifier = row.get_attribute("id").removeprefix("tarefa-")
        if task_id and identifier != task_id:
            continue
        dates = {}
        for key, prefix in (("prevista", "dataPrevistaTarefa"), ("fatal", "dataFatalTarefa")):
            raw = row.locator(f'[id="{prefix}-{identifier}"]').inner_text(timeout=5_000)
            match = re.search(r"\d{2}/\d{2}/\d{4}(?:\s+\d{1,2}:\d{2})?", raw)
            dates[key] = " ".join(match.group().split()) if match else None
        description = row.locator(f'[id="descricao-{identifier}"]')
        if task_id and not detail and description.count():
            expand = description.get_by_text("Ler mais", exact=True)
            if expand.count() and expand.first.is_visible():
                expand.first.click(timeout=5000)
        description_text = description.evaluate("""node => {
            const copy = node.cloneNode(true);
            for (const element of copy.querySelectorAll('button, a, span')) {
                if (/^(ler mais|ler menos)$/i.test(element.textContent.trim())) element.remove();
            }
            return copy.textContent.trim();
        }""") if description.count() else None
        customer = row.locator(f'[id="nomeClienteUnico-{identifier}"]')
        text = row.inner_text(timeout=5_000)
        process_number = extract_process_number(row, text)
        lines = [line.strip() for line in text.splitlines()]
        task_type = next((lines[i + 1] for i, line in enumerate(lines[:-1])
                          if line == "Tipo de Tarefa"), None)
        statuses = {"Pendente", "Em execução", "A confirmar", "Revisão", "Concluída", "Concluído"}
        responsible = row.evaluate("""row => Array.from(new Set(
            Array.from(row.querySelectorAll('img')).filter(img => img.getClientRects().length)
                .map(img => img.getAttribute('alt') || img.getAttribute('title')
                    || img.closest('[title]')?.getAttribute('title') || '')
                .map(name => name.trim()).filter(name => name.length > 2
                    && !/^(avatar|foto|imagem|usuário|responsável)$/i.test(name))
        )).join(', ')""")
        result.append({
            "id": identifier, **dates, "vinculo": process_number,
            "tipo": task_type, "situacao": next((line for line in lines if line in statuses), None),
            "cliente": customer.inner_text().removeprefix("Cliente").strip() if customer.count() else None,
            "descricao": description_text.removeprefix("Descrição").strip() if description_text else None,
            "responsaveis": responsible or None,
        })
        if detail and task_id and task_type:
            result[-1]["detalhes"] = read_task_detail(page, row, task_type)
            break
    if not control.is_checked():
        raise RuntimeError("O filtro solicitado deixou de estar selecionado.")
    return result


def pending_tasks_on(tasks, day):
    return [
        task for task in tasks
        if task["situacao"] == "Pendente"
        and any((task[key] or "").split(" ")[0] == day for key in ("prevista", "fatal"))
    ]


def main(task_filter=None, deadline=None, task_id=None, detail=False, date_field="fatal", daily=False):
    configured_profile = os.getenv("PROJURIS_PROFILE_DIR")
    profile = (Path(configured_profile) if configured_profile else
               Path(__file__).resolve().parents[2] / "work" / "projuris" / "firefox-profile").resolve()
    headless = os.getenv("PROJURIS_HEADLESS", "false").lower() == "true"
    require_session = os.getenv("PROJURIS_REQUIRE_SESSION") == "true"
    login_timeout = int(os.getenv("PROJURIS_LOGIN_TIMEOUT_MS", "120000"))
    profile.mkdir(parents=True, exist_ok=True, mode=0o700)
    with browser_context(headless, profile) as context:
        page = context.pages[0] if context.pages else context.new_page()
        page.goto(APP + "/home/tarefa" + ("?fr=HOJE" if task_filter == "hoje" else ""), wait_until="domcontentloaded", timeout=30_000)
        page.wait_for_function(
            """([app, login, requireSession]) =>
                (location.origin === app && !!document.querySelector('#visao-pessoal')) ||
                (location.origin === login &&
                    (requireSession || !!document.querySelector('input[name="password"]')))""",
            arg=[APP, LOGIN, require_session],
            timeout=30_000,
        )
        origin = urlsplit(page.url)
        if (origin.scheme, origin.netloc) == ("https", "login.projurisadv.com.br"):
            if require_session:
                print("A sessão do Projuris precisa ser renovada.", flush=True)
                raise SystemExit(3)
            print("Projuris solicitou login.", flush=True)
            username = os.getenv("PROJURIS_LOGIN")
            password = os.getenv("PROJURIS_PASSWORD")
            if username and password:
                page.locator('input[name="username"]').fill(username, timeout=5_000)
                page.locator('input[name="password"]').fill(password, timeout=5_000)
                page.locator('input[name="password"]').press("Enter", timeout=5_000)
            elif headless or task_filter:
                print("Sessão expirada e credenciais Projuris ausentes.", flush=True)
                raise SystemExit(3)
            if not headless:
                print("Se o Firefox solicitar alguma etapa adicional, conclua-a na janela aberta.", flush=True)
            try:
                page.wait_for_url(APP + "/**", timeout=login_timeout)
                page.locator("#visao-pessoal").wait_for(state="attached", timeout=15_000)
            except PlaywrightTimeout:
                print("Login não concluído dentro do prazo.", flush=True)
                raise SystemExit(3) from None
        else:
            print("Sessão existente aceita pelo Projuris.")

        if urlsplit(page.url).netloc != "app.projurisadv.com.br":
            raise RuntimeError("Painel autenticado não confirmado.")
        if task_filter:
            tasks = read_tasks(page, task_filter, task_id, detail)
            day = deadline.strftime("%d/%m/%Y") if deadline else None
            if daily:
                matches = pending_tasks_on(tasks, day)
            else:
                matches = [task for task in tasks if not day or (task[date_field] or "").startswith(day)]
            print(json.dumps({
                "filtro": task_filter, "data_fatal": deadline.isoformat() if deadline else None,
                "tarefas_lidas": len(tasks), "cobertura": "linhas carregadas no painel pessoal",
                "tarefas": matches,
            }, ensure_ascii=True))
    print("Painel autenticado confirmado. Perfil Firefox persistido.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--today", action="store_true", help="Consulta as tarefas visíveis no filtro Hoje.")
    parser.add_argument("--filter", choices=FILTERS, help="Filtro do painel pessoal.")
    parser.add_argument("--deadline", help="Data fatal no formato AAAA-MM-DD ou hoje.")
    parser.add_argument("--date-field", choices=("fatal", "prevista"), default="fatal")
    parser.add_argument("--daily", action="store_true")
    parser.add_argument("--task-id")
    parser.add_argument("--detail", action="store_true")
    args = parser.parse_args()
    if args.daily and not args.deadline:
        parser.error("--daily exige --deadline.")
    if args.task_id and not re.fullmatch(r"[0-9]{1,18}", args.task_id):
        parser.error("ID da tarefa inválido.")
    deadline = None
    if args.deadline:
        try:
            deadline = (datetime.now(ZoneInfo("America/Sao_Paulo")).date()
                        if args.deadline.lower() == "hoje" else date.fromisoformat(args.deadline))
        except ValueError:
            parser.error("Use --deadline hoje ou uma data no formato AAAA-MM-DD.")
    try:
        main(task_filter=args.filter or ("todas" if deadline else "hoje" if args.today else None),
             deadline=deadline, task_id=args.task_id, detail=args.detail, date_field=args.date_field, daily=args.daily)
    except PlaywrightTimeout as error:
        raise SystemExit(f"Tempo limite no Projuris. {str(error).splitlines()[0]}") from None
