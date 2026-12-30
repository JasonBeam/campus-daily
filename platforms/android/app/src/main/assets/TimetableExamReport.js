(() => {
    const result = value => JSON.stringify(value);
    const state = window.__campusExamSync ??= {};
    if (state.result) return result(state.result);
    const status = { stage: 'exams' };
    const content = element => (element?.textContent || '').replace(/\s+/g, ' ').trim();
    const child = (doc, id) => {
        try { return doc?.getElementById(id)?.contentDocument; }
        catch (_) { return null; }
    };
    const options = control => [...(control?.options || [])].filter(option => option.value.trim() !== '' && !option.disabled);
    const selectOption = (control, value) => {
        if (!control) return;
        const target = String(value ?? '');
        const list = Array.from(control.options || []);
        let matched = -1;
        for (let i = 0; i < list.length; i++) {
            const ok = list[i].value === target || list[i].value.trim() === target.trim();
            list[i].selected = ok;
            if (ok && matched < 0) matched = i;
        }
        if (matched >= 0) {
            control.selectedIndex = matched;
            control.value = list[matched].value;
        } else {
            control.value = target;
        }
    };
    const examPath = /\/student\/ksap\.ksapb\.html$/;
    if (!examPath.test(location.pathname) && !location.pathname.endsWith('/frame/homes.action')) return result({ stage: 'loading' });
    if (!document.body || state.running) return result(status);

    let exam = document;
    if (!examPath.test(location.pathname)) {
        if (!state.frame) {
            state.frame = document.createElement('iframe');
            state.frame.hidden = true;
            state.frame.src = '../student/ksap.ksapb.html?menucode=S20403&bqflag=1';
            document.body.appendChild(state.frame);
            state.loadedAt = Date.now();
        }
        try { exam = state.frame.contentDocument; } catch (_) { exam = null; }
        if (!options(exam?.getElementById('xnxq')).length && Date.now() - state.loadedAt > 10_000) {
            const desk = child(document, 'frmDesk');
            const deskFrames = Array.from(desk?.querySelectorAll('iframe') || [], frame => {
                try { return frame.contentDocument; } catch (_) { return null; }
            });
            const nested = [desk, ...deskFrames];
            exam = nested.find(doc => options(doc?.getElementById('xnxq')).length && doc?.getElementById('kslc'));
            if (!exam && !state.menu) {
                const menu = document.querySelector('li[data-code="S204"], li[title="课程考试"]');
                if (menu) { state.menu = true; menu.click(); }
            }
            if (!exam && !state.tab) {
                const tab = Array.from(desk?.querySelectorAll('a') || []).find(link => link.title === '考试安排表' || content(link) === '考试安排表');
                if (tab) { state.tab = true; tab.click(); }
            }
        }
    }

    const term = exam?.getElementById('xnxq');
    const rotation = exam?.getElementById('kslc');
    const report = exam?.getElementById('frmReport');
    // Wait for real non-empty semester options; ksap.ksapb.html starts with a blank <option value="">
    // before getDropLists.action finishes populating terms.
    if (!options(term).length || !rotation || !report) return result(status);
    const win = exam.defaultView;
    if (win.location.origin !== location.origin || !examPath.test(win.location.pathname)) return result(status);
    state.running = true;

    const delay = ms => new Promise(resolve => setTimeout(resolve, ms));
    const rowText = row => Array.from(row.cells, content);
    const readReport = (doc, round) => {
        if (!doc?.body) return null;
        if (/没有检索到记录|未查询到考试安排|暂无考试安排/.test(content(doc.body))) return [];
        // Scan innermost tables first so an outer layout wrapper table never shadows the inner exam table.
        const tables = Array.from(doc.querySelectorAll('table')).reverse();
        for (const table of tables) {
            for (const [index, row] of Array.from(table.rows).entries()) {
                const titles = rowText(row).map(title => title.replace(/\s+/g, ''));
                if (titles.length < 3 || titles.length > 15) continue;
                const name = titles.findIndex(title => title.length <= 20 && ['课程', '课程名称', '考试课程'].includes(title));
                const time = titles.findIndex(title => title.length <= 20 && title.includes('考试时间'));
                if (name < 0 || time < 0) continue;
                const room = titles.findIndex(title => title.length <= 20 && /地点|考场/.test(title));
                const seat = titles.findIndex(title => title.length <= 20 && title.includes('座位'));
                return Array.from(table.rows).slice(index + 1).map(rowText).filter(cells => cells.length > Math.max(name, time) && cells[name] && cells[name] !== '课程')
                    .map(cells => ({ name: cells[name], time: cells[time], room: cells[room] || '', seat: cells[seat] || '', round }));
            }
        }
        return null;
    };

    const query = async (semester, round) => {
        const form = exam.getElementById('ActionForm');
        const button = exam.getElementById('btnQry');
        if (button) {
            const displayed = await new Promise(resolve => {
                let settled = false;
                const finish = value => {
                    if (settled) return;
                    settled = true;
                    report.removeEventListener('load', done);
                    clearTimeout(timeout);
                    resolve(value);
                };
                const done = () => {
                    const doc = child(exam, 'frmReport');
                    if (!doc?.URL.includes('ksap.ksapb_date.jsp')) return;
                    setTimeout(() => finish(readReport(doc, content(round))), 100);
                };
                const timeout = setTimeout(() => finish(null), 6_000);
                report.addEventListener('load', done);
                if (term.value !== semester.value) selectOption(term, semester.value);
                selectOption(rotation, round.value);
                rotation.dispatchEvent(new win.Event('change', { bubbles: true }));
                button.click();
            });
            if (displayed !== null) return displayed;
        }
        const endpoint = new URL('ksap.ksapb_date.jsp', win.location.href);
        if (endpoint.origin !== location.origin) return null;
        const data = form ? new URLSearchParams(new win.FormData(form)) : new URLSearchParams();
        data.set('xnxq', semester.value);
        data.set('kslc', round.value);
        const match = semester.value.trim().match(/^(\d{4})-?(\d+)$/);
        if (match) {
            if (!(data.get('xn') || '').trim()) data.set('xn', match[1]);
            if (!(data.get('xq') || '').trim()) data.set('xq', match[2]);
        }
        if (!(data.get('menucode_current') || '').trim()) data.set('menucode_current', 'S20403');
        if (content(semester) && !(data.get('title') || '').trim()) data.set('title', content(semester));
        const response = await win.fetch(endpoint, { method: 'POST', body: data, credentials: 'same-origin', redirect: 'error' });
        if (!response.ok) return null;
        const encoding = /utf-?8/i.test(response.headers.get('content-type') || '') ? 'utf-8' : 'gb18030';
        const html = new TextDecoder(encoding).decode(await response.arrayBuffer());
        return readReport(new DOMParser().parseFromString(html, 'text/html'), content(round));
    };

    (async () => {
        const current = options(term).sort((a, b) => b.value.localeCompare(a.value))[0];
        if (!current || !content(current)) throw new Error();
        if (term.value !== current.value || !options(rotation).length) {
            if (term.value !== current.value) rotation.replaceChildren();
            selectOption(term, current.value);
            term.dispatchEvent(new win.Event('change', { bubbles: true }));
            for (let wait = 0; wait < 40 && !options(rotation).length; wait++) {
                if (wait === 10 && typeof win.cGrade === 'function') {
                    try { win.cGrade(); } catch (_) {}
                }
                await delay(150);
            }
        }
        const rounds = options(rotation).sort((a, b) => {
            const rank = option => content(option).includes('期末') ? 0 : content(option).includes('期中') ? 1 : 2;
            return rank(a) - rank(b);
        });
        if (!rounds.length && rotation.options.length === 0) throw new Error();
        const exams = [];
        for (const round of rounds) {
            const rows = await query(current, round);
            if (rows === null) throw new Error();
            exams.push(...rows);
        }
        state.result = { stage: 'examReport', semester: content(current), exams };
    })().catch(() => { state.result = { stage: 'examError' }; });
    return result(status);
})()
