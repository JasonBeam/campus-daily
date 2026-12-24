(() => {
    const collect = (parent, id) => {
        try { return parent?.getElementById(id)?.contentDocument ?? null; }
        catch (_) { return null; }
    };
    const label = element => (element?.textContent || '').trim();
    const desk = collect(document, 'frmDesk');
    const schedule = collect(desk, 'frame_1') || document;
    const report = collect(schedule, 'frmReport') || schedule;
    const semester = label(schedule.querySelector('select[name*="xnxq"] :checked, #sel_xnxq :checked'));
    const days = [...report.querySelectorAll('table')];
    const grid = days.find(table => {
        const head = label(table.rows[0]) + label(table.rows[1]);
        return head.includes('星期一') && head.includes('星期日');
    });
    const summaryTable = days.find(table => table !== grid &&
        label(table).includes('上课班级代码') && label(table).includes('上课时间地点'));

    if (grid && summaryTable && report.readyState === 'complete') {
        const blocks = [];
        for (const row of grid.rows) {
            if (row.cells.length < 7 || label(row).includes('星期一')) continue;
            Array.from(row.cells).slice(-7).forEach((cell, index) => {
                for (const name of cell.querySelectorAll('font')) {
                    const source = name.closest('div') || cell;
                    if (!label(name) || source.classList.contains('div_nokb')) continue;
                    const rest = report.createRange();
                    rest.setStartAfter(name);
                    rest.setEnd(source, source.childNodes.length);
                    blocks.push({ day: index + 1, name: label(name), details: rest.toString().trim() });
                }
            });
        }
        const summary = Array.from(summaryTable.rows)
            .filter(row => row.cells.length >= 8 && !label(row.cells[0]).includes('上课班级代码'))
            .map(row => ({ name: label(row.cells[1]), teacher: label(row.cells[5]), description: label(row.cells[7]) }));
        return JSON.stringify({ stage: 'report', semester, blocks, summary, ...window.__campusTeachingCalendar });
    }

    if (!location.pathname.endsWith('/frame/homes.action')) return JSON.stringify({ stage: 'loading' });
    if (!window.__campusTeachingCalendar) {
        const selector = desk?.getElementById('jxz') || document.getElementById('jxz');
        const monday = label(selector?.ownerDocument.body).match(/一\s*(\d{1,2})-(\d{1,2})/);
        if (selector && monday) {
            window.__campusTeachingCalendar = {
                currentWeek: Number(selector.value), mondayMonth: Number(monday[1]), mondayDay: Number(monday[2]),
                totalWeeks: Math.max(0, ...Array.from(selector.options, option => Number(option.value) || 0))
            };
        }
    }
    window.__campusHomePolls = (window.__campusHomePolls || 0) + 1;
    if (!window.__campusOpenedSchedule && (window.__campusTeachingCalendar || window.__campusHomePolls >= 6)) {
        const menu = document.querySelector('li[data-code="S203"], li[title="教学安排"]');
        if (menu) {
            window.__campusOpenedSchedule = true;
            menu.click();
        }
    }
    if (window.__campusOpenedSchedule && !window.__campusOpenedPersonalSchedule && !collect(desk, 'frame_1')) {
        const personal = desk?.querySelector('a[title="个人课表"], a[href="#content_1"]');
        if (personal) {
            window.__campusOpenedPersonalSchedule = true;
            personal.click();
        }
    }
    return JSON.stringify({ stage: 'timetable' });
})()
