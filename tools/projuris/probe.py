import json

from invisible_playwright import InvisiblePlaywright


with InvisiblePlaywright() as browser:
    page = browser.new_page()
    page.set_content("""
        <button onclick="document.querySelector('output').textContent='ok'">
            Consultar
        </button>
        <output></output>
        <div style="height: 3000px"></div>
    """)
    page.get_by_role("button", name="Consultar").click()
    page.locator("output").get_by_text("ok", exact=True).wait_for()
    page.wait_for_timeout(2000)
    for _ in range(6):
        page.mouse.wheel(0, 90)
        page.wait_for_timeout(100)
    page.wait_for_function("window.scrollY > 0")
    print(json.dumps({"status": "ok", "browser": browser.browser_type.name}))
