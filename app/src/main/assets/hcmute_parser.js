/**
 * HCMUTE Student Portal & LMS Parser
 * Extracts schedules, exams, marks, info, LMS courses/events AND auto-scans Google Meet links inside each LMS course.
 */
(function () {
  const MEET_REGEX = /https:\/\/meet\.google\.com\/[a-z]{3}-[a-z]{4}-[a-z]{3}/gi;

  function cleanText(s) {
    return (s || '').replace(/\s+/g, ' ').trim();
  }

  function extractMeetLinksFromHtml(html) {
    const found = [];
    const seen = new Set();
    if (!html) return found;

    let doc;
    try {
      doc = new DOMParser().parseFromString(html, 'text/html');
    } catch (e) {
      doc = null;
    }

    if (doc) {
      // 1. Scan <a> tags with meet.google.com href
      doc.querySelectorAll('a[href*="meet.google.com/"]').forEach(a => {
        const href = (a.getAttribute('href') || '').trim();
        const matches = href.match(MEET_REGEX);
        if (!matches) return;
        matches.forEach(rawUrl => {
          const url = rawUrl.toLowerCase();
          if (seen.has(url)) return;
          seen.add(url);
          let label = cleanText(a.textContent);
          if (!label || label.includes('meet.google.com')) {
            const parent = a.closest('li, p, div.activity-item, div.activityname, td, tr');
            if (parent) label = cleanText(parent.textContent).replace(rawUrl, '').trim();
          }
          // Prefer short class/group label if found (e.g. 04TX, 01TX, Nhóm 1)
          const codeMatch = label.match(/\b(\d{1,2}\s*TX|nh[oó]m\s*\d+|l[oớ]p\s*\w+)\b/i);
          if (codeMatch) label = codeMatch[1].toUpperCase();
          else if (label.length > 48) label = label.slice(0, 48) + '…';
          found.push({ label: label || '', url });
        });
      });
    }

    // 2. Fallback regex scan across raw HTML (catches plain-text links)
    let m;
    MEET_REGEX.lastIndex = 0;
    while ((m = MEET_REGEX.exec(html)) !== null) {
      const url = m[0].toLowerCase();
      if (seen.has(url)) continue;
      seen.add(url);
      const start = Math.max(0, m.index - 80);
      const end = Math.min(html.length, m.index + m[0].length + 40);
      const snippet = cleanText(html.slice(start, end).replace(/<[^>]+>/g, ' ').replace(m[0], ''));
      const codeMatch = snippet.match(/\b(\d{1,2}\s*TX|nh[oó]m\s*\d+|l[oớ]p\s*\w+)\b/i);
      found.push({ label: codeMatch ? codeMatch[1].toUpperCase() : '', url });
    }

    return found;
  }

  function parseLmsMyFromDoc(doc) {
    const userName = cleanText(
      (doc.querySelector('.usertext, .usermenu .userbutton, [data-region="user-menu"] .usertext') || {}).textContent
    );

    const courses = [];
    const seenCourse = new Set();

    // Moodle dashboard / course overview cards
    doc.querySelectorAll('a[href*="/course/view.php?id="]').forEach(a => {
      const href = a.getAttribute('href') || '';
      const idMatch = href.match(/[?&]id=(\d+)/);
      if (!idMatch) return;
      const id = idMatch[1];
      if (seenCourse.has(id)) return;
      seenCourse.add(id);

      const url = href.startsWith('http') ? href : ('https://lms.hcmute.edu.vn' + href);
      const card = a.closest('.course-info-container, .dashboard-card, .coursebox, li, .card') || a.parentElement;
      const nameEl = card ? card.querySelector('.coursename, .multiline, h4, h3') : null;
      let name = cleanText((nameEl ? nameEl.textContent : a.textContent).replace(/^Tên khóa học\s*/i, ''));
      if (!name) name = cleanText(a.textContent);

      // Extract course code if present in name e.g. MATH132401_04TX
      const codeMatch = name.match(/([A-Z]{2,6}\d{4,6}[A-Z0-9_]*)/);
      const code = codeMatch ? codeMatch[1] : '';

      const catEl = card ? card.querySelector('.text-muted, .categoryname') : null;
      const category = catEl ? cleanText(catEl.textContent) : '';

      let progress = null;
      const progEl = card ? card.querySelector('.progress-text strong, [aria-valuenow]') : null;
      if (progEl) {
        const val = progEl.getAttribute('aria-valuenow') || (progEl.textContent || '').replace(/[^\d]/g, '');
        if (val !== '') progress = parseInt(val, 10);
      }

      courses.push({
        id,
        code,
        name,
        category,
        url,
        progress: isNaN(progress) ? null : progress,
        meetLinks: []
      });
    });

    // Upcoming events / deadlines
    const events = [];
    const seenEv = new Set();
    doc.querySelectorAll('[data-region="event-list-item"], .event[data-event-id], .calendar_event_course').forEach(el => {
      const linkEl = el.querySelector('a[href]');
      const title = cleanText((el.querySelector('h6, .event-name, .name') || linkEl || el).textContent);
      const url = linkEl ? (linkEl.href || linkEl.getAttribute('href') || '') : '';
      if (!title || seenEv.has(title + url)) return;
      seenEv.add(title + url);
      const courseEl = el.querySelector('.course-name, small');
      const timeEl = el.querySelector('.date, time, .event-time');
      const lowerTitle = title.toLowerCase();
      const type = lowerTitle.includes('quiz') || lowerTitle.includes('trắc nghiệm') || lowerTitle.includes('kiểm tra')
        ? 'quiz'
        : (lowerTitle.includes('assign') || lowerTitle.includes('nộp') || lowerTitle.includes('bài tập') ? 'assignment' : 'event');
      events.push({
        title,
        courseName: courseEl ? cleanText(courseEl.textContent) : '',
        timeText: timeEl ? cleanText(timeEl.textContent) : '',
        url,
        type
      });
    });

    return { userName, courses, events };
  }

  async function fetchEnrolledCoursesAjax(sesskey) {
    try {
      const resp = await fetch('https://lms.hcmute.edu.vn/lib/ajax/service.php?sesskey=' + encodeURIComponent(sesskey) + '&info=core_course_get_enrolled_courses_by_timeline_classification', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        credentials: 'include',
        body: JSON.stringify([{
          index: 0,
          methodname: 'core_course_get_enrolled_courses_by_timeline_classification',
          args: { offset: 0, limit: 0, classification: 'all', sort: 'fullname' }
        }])
      });
      const json = await resp.json();
      if (json && json[0] && !json[0].error && json[0].data && Array.isArray(json[0].data.courses)) {
        return json[0].data.courses.map(c => {
          const name = cleanText(c.fullname || c.shortname || '');
          const codeMatch = (c.shortname || name).match(/([A-Z]{2,6}\d{4,6}[A-Z0-9_]*)/);
          return {
            id: String(c.id || ''),
            code: codeMatch ? codeMatch[1] : (c.shortname || ''),
            name,
            category: cleanText(c.coursecategory || ''),
            url: c.viewurl || ('https://lms.hcmute.edu.vn/course/view.php?id=' + c.id),
            progress: typeof c.progress === 'number' ? Math.round(c.progress) : null,
            meetLinks: []
          };
        });
      }
    } catch (e) { }
    return [];
  }

  async function fetchCourseMeetLinks(course) {
    if (!course || !course.url) return [];
    try {
      const resp = await fetch(course.url, { credentials: 'include' });
      if (!resp.ok) return [];
      const html = await resp.text();
      return extractMeetLinksFromHtml(html);
    } catch (e) {
      return [];
    }
  }

  async function fetchLmsDataAsync() {
    const base = parseLmsMyFromDoc(document);
    let courses = base.courses || [];

    // Prefer Moodle AJAX if sesskey is available
    const sessMatch = document.documentElement.innerHTML.match(/"sesskey"\s*:\s*"([^"]+)"/)
      || (window.M && window.M.cfg && window.M.cfg.sesskey ? [null, window.M.cfg.sesskey] : null);

    if (sessMatch && sessMatch[1]) {
      const ajaxCourses = await fetchEnrolledCoursesAjax(sessMatch[1]);
      if (ajaxCourses.length > 0) {
        courses = ajaxCourses;
      }
    }

    // Auto-scan Google Meet links inside each course page (limit concurrency to 4)
    const batchSize = 4;
    for (let i = 0; i < courses.length; i += batchSize) {
      const slice = courses.slice(i, i + batchSize);
      await Promise.all(slice.map(async c => {
        c.meetLinks = await fetchCourseMeetLinks(c);
      }));
    }

    return {
      type: 'lms',
      data: {
        userName: base.userName,
        courses,
        events: base.events || []
      }
    };
  }

  function getHeaderMap(table) {
    const map = {};
    const ths = table.querySelectorAll('thead th, tr:first-child th, tr:first-child td');
    ths.forEach((th, idx) => {
      const t = cleanText(th.textContent).toLowerCase();
      map[t] = idx;
    });
    return map;
  }

  function findColIndex(headerMap, keywords) {
    for (const [label, idx] of Object.entries(headerMap)) {
      if (keywords.some(k => label.includes(k))) return idx;
    }
    return -1;
  }

  function parseSchedules() {
    const items = [];
    let weekRange = '';
    const allText = document.body ? document.body.innerText : '';
    const wkMatch = allText.match(/(\d{1,2}\/\d{1,2}\/\d{4})\s*(?:-|đến|to)\s*(\d{1,2}\/\d{1,2}\/\d{4})/i);
    if (wkMatch) weekRange = `${wkMatch[1]} - ${wkMatch[2]}`;

    const dayKeywords = ['thứ 2', 'thứ 3', 'thứ 4', 'thứ 5', 'thứ 6', 'thứ 7', 'chủ nhật'];

    document.querySelectorAll('table').forEach(table => {
      const hMap = getHeaderMap(table);
      const colCode = findColIndex(hMap, ['mã mh', 'mã học phần', 'mã môn']);
      const colName = findColIndex(hMap, ['tên mh', 'tên học phần', 'tên môn', 'môn học']);
      const colRoom = findColIndex(hMap, ['phòng']);
      const colPeriod = findColIndex(hMap, ['tiết']);
      const colLecturer = findColIndex(hMap, ['giảng viên', 'gv']);
      const colDay = findColIndex(hMap, ['thứ']);

      // Case A: Standard list table
      if (colName !== -1 && (colPeriod !== -1 || colRoom !== -1)) {
        table.querySelectorAll('tbody tr').forEach(tr => {
          const tds = tr.querySelectorAll('td');
          if (tds.length < 3) return;
          const subject = cleanText(tds[colName]?.textContent);
          if (!subject) return;
          let dayIndex = 0;
          if (colDay !== -1 && tds[colDay]) {
            const dText = cleanText(tds[colDay].textContent).toLowerCase();
            if (dText.includes('cn') || dText.includes('chủ nhật')) dayIndex = 6;
            else {
              const dm = dText.match(/(\d)/);
              if (dm) dayIndex = Math.max(0, Math.min(6, parseInt(dm[1], 10) - 2));
            }
          }
          items.push({
            code: colCode !== -1 ? cleanText(tds[colCode]?.textContent) : '',
            subject,
            periods: colPeriod !== -1 ? cleanText(tds[colPeriod]?.textContent) : '',
            room: colRoom !== -1 ? cleanText(tds[colRoom]?.textContent) : 'Online',
            lecturer: colLecturer !== -1 ? cleanText(tds[colLecturer]?.textContent) : '',
            dayIndex,
            weekRange
          });
        });
      } else {
        // Case B: Grid timetable (columns = Thứ 2..CN)
        const headers = Array.from(table.querySelectorAll('thead th, tr:first-child th')).map(th => cleanText(th.textContent).toLowerCase());
        const hasDays = headers.some(h => dayKeywords.some(k => h.includes(k)));
        if (!hasDays) return;

        table.querySelectorAll('tbody tr').forEach(tr => {
          const tds = tr.querySelectorAll('td');
          tds.forEach((td, cIdx) => {
            const hText = headers[cIdx] || '';
            let dayIndex = -1;
            for (let d = 0; d < dayKeywords.length; d++) {
              if (hText.includes(dayKeywords[d]) || (d === 6 && hText === 'cn')) {
                dayIndex = d;
                break;
              }
            }
            if (dayIndex === -1) return;
            const txt = cleanText(td.textContent);
            if (!txt || txt.length < 3) return;
            const pMatch = txt.match(/tiết\s*:?\s*(\d+(?:\s*->\s*\d+|\s*-\s*\d+)?)/i);
            const rMatch = txt.match(/phòng\s*:?\s*([^\s,;|]+)/i);
            const gvMatch = txt.match(/(?:gv|giảng viên)\s*:?\s*([^,|;]+)/i);
            const subjectLine = cleanText((td.querySelector('b, strong, .subject') || {}).textContent) || txt.split(/tiết|phòng/i)[0].trim();
            if (!subjectLine) return;
            items.push({
              code: '',
              subject: subjectLine,
              periods: pMatch ? pMatch[1].replace(/\s*-\s*/, ' -> ') : '',
              room: rMatch ? rMatch[1] : 'Online',
              lecturer: gvMatch ? cleanText(gvMatch[1]) : '',
              dayIndex,
              weekRange
            });
          });
        });
      }
    });

    return { type: 'schedules', data: { weekRange, items } };
  }

  function parseExams() {
    const exams = [];
    const seen = new Set();
    document.querySelectorAll('table').forEach(table => {
      const hMap = getHeaderMap(table);
      const colName = findColIndex(hMap, ['tên mh', 'tên học phần', 'tên môn', 'môn học']);
      const colDate = findColIndex(hMap, ['ngày thi', 'ngày']);
      const colTime = findColIndex(hMap, ['giờ thi', 'giờ', 'ca thi']);
      const colRoom = findColIndex(hMap, ['phòng thi', 'phòng']);
      const colSbd = findColIndex(hMap, ['sbd', 'số báo danh']);
      const colFormat = findColIndex(hMap, ['hình thức', 'ghi chú']);

      if (colDate === -1 && colTime === -1) return;

      table.querySelectorAll('tbody tr').forEach(tr => {
        const tds = tr.querySelectorAll('td');
        if (tds.length < 4) return;
        const rowText = cleanText(tr.textContent);

        let date = colDate !== -1 ? cleanText(tds[colDate]?.textContent) : '';
        if (!date || !/\d{1,2}\/\d{1,2}\/\d{4}/.test(date)) {
          const dm = rowText.match(/\d{1,2}\/\d{1,2}\/\d{4}/);
          if (dm) date = dm[0];
        }

        let time = colTime !== -1 ? cleanText(tds[colTime]?.textContent) : '';
        if (!time || !/\d{1,2}[g:]\d{2}/i.test(time)) {
          const tm = rowText.match(/\d{1,2}[g:]\d{2}/i);
          if (tm) time = tm[0];
        }

        let subject = colName !== -1 ? cleanText(tds[colName]?.textContent) : cleanText(tds[0]?.textContent);
        if (!subject || /^\d+$/.test(subject)) {
          subject = cleanText(tds[0]?.textContent);
        }

        const room = colRoom !== -1 ? cleanText(tds[colRoom]?.textContent) : '';
        const sbd = colSbd !== -1 ? cleanText(tds[colSbd]?.textContent) : '';
        const format = colFormat !== -1 ? cleanText(tds[colFormat]?.textContent) : '';

        if (date || subject) {
          const dedupKey = `${subject.toLowerCase()}|${date}|${time}|${room}`;
          if (!seen.has(dedupKey)) {
            seen.add(dedupKey);
            exams.push({ subject, date, time, room, sbd, format });
          }
        }
      });
    });
    return { type: 'exams', data: exams };
  }

  function parseMarks() {
    const subjects = [];
    document.querySelectorAll('table').forEach(table => {
      const hMap = getHeaderMap(table);
      const colCode = findColIndex(hMap, ['mã mh', 'mã học phần', 'mã môn']);
      const colName = findColIndex(hMap, ['tên mh', 'tên học phần', 'tên môn', 'môn học']);
      const colTc = findColIndex(hMap, ['tc', 'tín chỉ', 'số tc']);
      const col10 = findColIndex(hMap, ['điểm 10', 'hệ 10', 'tk 10', 'điểm tk']);
      const col4 = findColIndex(hMap, ['điểm 4', 'hệ 4', 'tk 4']);
      const colLetter = findColIndex(hMap, ['điểm chữ', 'hệ chữ', 'chữ']);

      if (colName === -1 || colTc === -1) return;

      table.querySelectorAll('tbody tr').forEach(tr => {
        const tds = tr.querySelectorAll('td');
        if (tds.length < 4) return;
        const name = cleanText(tds[colName]?.textContent);
        if (!name) return;
        const score10 = col10 !== -1 ? cleanText(tds[col10]?.textContent) : '';
        const score4 = col4 !== -1 ? cleanText(tds[col4]?.textContent) : '';
        const letter = colLetter !== -1 ? cleanText(tds[colLetter]?.textContent) : '';
        const num10 = parseFloat(score10);
        const passed = letter !== 'F' && (isNaN(num10) ? false : num10 >= 5.0);

        subjects.push({
          term: 'HK01',
          year: '2026-2027',
          code: colCode !== -1 ? cleanText(tds[colCode]?.textContent) : '',
          name,
          credits: parseFloat(cleanText(tds[colTc]?.textContent)) || 0,
          score10,
          score4,
          letter,
          passed
        });
      });
    });
    return { type: 'marks', data: { subjects, summary: null } };
  }

  function parseInfo() {
    const info = {};

    // Cách 1: Quét theo bảng <tr><td> (tách riêng Khóa học và Niên khóa)
    document.querySelectorAll('table tr').forEach(tr => {
      const cells = tr.querySelectorAll('td, th');
      if (cells.length < 2) return;
      const k = cleanText(cells[0].textContent).toLowerCase();
      const v = cleanText(cells[1].textContent);
      if (!v) return;

      if (!info.mssv && (k.includes('mã sinh viên') || k.includes('mã sv') || k.includes('mssv'))) info.mssv = v;
      if (!info.name && (k.includes('họ và tên') || k.includes('họ tên'))) info.name = v;
      if (!info.className && (k.includes('lớp sinh viên') || k.includes('lớp sinh hoạt') || k === 'lớp' || k.includes('lớp học'))) info.className = v;
      if (!info.academicYear && k.includes('niên khóa')) info.academicYear = v;
    });

    // Cách 2: Quét theo innerText (chỉ bắt "niên khóa", KHÔNG bắt "khóa học")
    const lines = (document.body ? document.body.innerText : '')
      .split(/\r?\n/)
      .map(s => cleanText(s))
      .filter(Boolean);

    for (let i = 0; i < lines.length; i++) {
      const line = lines[i];
      const lower = line.toLowerCase();
      const nextLine = lines[i + 1] || '';

      if (!info.mssv && (lower.includes('mã sinh viên') || lower.includes('mã sv') || lower.includes('mssv'))) {
        const m = line.match(/([0-9A-Z]{6,12})/i) || nextLine.match(/^([0-9A-Z]{6,12})$/i);
        if (m) info.mssv = m[1];
      }
      if (!info.name && (lower.includes('họ và tên') || lower.includes('họ tên'))) {
        const m = line.match(/[:\-]\s*(.+)$/);
        info.name = cleanText(m ? m[1] : nextLine);
      }
      if (!info.className && (lower.includes('lớp sinh viên') || lower.includes('lớp sinh hoạt') || lower === 'lớp')) {
        const m = line.match(/[:\-]\s*(.+)$/);
        const val = cleanText(m ? m[1] : nextLine);
        if (val && val.length >= 3) info.className = val;
      }
      if (!info.academicYear && lower.includes('niên khóa')) {
        const m = line.match(/(\d{2}\/\d{4}\s*-\s*\d{2}\/\d{4})/) || nextLine.match(/(\d{2}\/\d{4}\s*-\s*\d{2}\/\d{4})/);
        if (m) {
          info.academicYear = cleanText(m[1]);
        } else {
          const m2 = line.match(/[:\-]\s*(.+)$/);
          const val = cleanText(m2 ? m2[1] : nextLine);
          if (val && /\d{4}/.test(val)) info.academicYear = val;
        }
      }
    }

    return { type: 'info', data: info };
  }

  function parseCurrentPage() {
    const href = (window.location.href || '').toLowerCase();
    if (href.includes('online.hcmute.edu.vn/login') || href.includes('signin')) {
      return { type: 'login_required', data: null };
    }
    if (href.includes('/student/schedules')) return parseSchedules();
    if (href.includes('/student/exam')) return parseExams();
    if (href.includes('/student/marks')) return parseMarks();
    if (href.includes('/student/info')) return parseInfo();
    if (href.includes('lms.hcmute.edu.vn')) return { type: 'lms', data: parseLmsMyFromDoc(document) };
    return null;
  }
  function selectNextWeekSchedule() {
    const parseDate = (s) => {
      const m = s.match(/(\d{1,2})\/(\d{1,2})\/(\d{4})/);
      if (!m) return null;
      return new Date(parseInt(m[3], 10), parseInt(m[2], 10) - 1, parseInt(m[1], 10));
    };

    const weekRegex = /\d{1,2}\/\d{1,2}\/\d{4}\s*-\s*\d{1,2}\/\d{1,2}\/\d{4}/;

    // Cách 1: Dropdown <select> chuẩn
    const selects = Array.from(document.querySelectorAll('select'));
    for (const sel of selects) {
      const opts = Array.from(sel.options || []);
      const isWeekSelect = opts.some(o => weekRegex.test(o.text || o.value || ''));
      if (!isWeekSelect) continue;

      const curIdx = sel.selectedIndex;
      if (curIdx >= 0 && curIdx < opts.length - 1) {
        sel.selectedIndex = curIdx + 1;
        sel.dispatchEvent(new Event('change', { bubbles: true }));
        return true;
      }
      // Fallback: tìm option có ngày bắt đầu > ngày hiện tại
      const curText = (opts[curIdx]?.text || '');
      const curDate = parseDate(curText);
      if (curDate) {
        const nextOpt = opts.find(o => {
          const d = parseDate(o.text || '');
          return d && d > curDate;
        });
        if (nextOpt) {
          sel.value = nextOpt.value;
          sel.dispatchEvent(new Event('change', { bubbles: true }));
          return true;
        }
      }
    }

    // Cách 2: Dropdown tự chế (MUI / AntD / div select)
    const allEls = Array.from(document.querySelectorAll('div, button, span, input'));
    const trigger = allEls.find(el => {
      const txt = (el.textContent || el.value || '').trim();
      return weekRegex.test(txt) && txt.length < 40 && el.children.length === 0;
    });
    if (!trigger) return false;

    const curDate = parseDate(trigger.textContent || trigger.value || '');
    // Mở dropdown
    trigger.click();

    // Chờ menu xổ ra rồi chọn dòng tuần tiếp theo có ngày bắt đầu > tuần hiện tại
    setTimeout(() => {
      const items = Array.from(document.querySelectorAll('li, [role="option"], .MuiMenuItem-root, .ant-select-item-option, div'))
        .filter(el => {
          const t = (el.textContent || '').trim();
          return weekRegex.test(t) && t.length < 40 && el !== trigger;
        });

      let target = null;
      let minDiff = Infinity;
      for (const item of items) {
        const d = parseDate(item.textContent || '');
        if (d && curDate && d > curDate) {
          const diff = d - curDate;
          if (diff < minDiff) {
            minDiff = diff;
            target = item;
          }
        }
      }
      if (target) target.click();
    }, 300);

    return true;
  }
  function selectNextWeekSchedule() {
    const parseDate = (s) => {
      const m = s.match(/(\d{1,2})\/(\d{1,2})\/(\d{4})/);
      if (!m) return null;
      return new Date(parseInt(m[3], 10), parseInt(m[2], 10) - 1, parseInt(m[1], 10));
    };

    const weekRegex = /\d{1,2}\/\d{1,2}\/\d{4}\s*-\s*\d{1,2}\/\d{1,2}\/\d{4}/;

    // Cách 1: Dropdown <select> chuẩn
    const selects = Array.from(document.querySelectorAll('select'));
    for (const sel of selects) {
      const opts = Array.from(sel.options || []);
      const isWeekSelect = opts.some(o => weekRegex.test(o.text || o.value || ''));
      if (!isWeekSelect) continue;

      const curIdx = sel.selectedIndex;
      if (curIdx >= 0 && curIdx < opts.length - 1) {
        sel.selectedIndex = curIdx + 1;
        sel.dispatchEvent(new Event('change', { bubbles: true }));
        return true;
      }
      const curText = (opts[curIdx]?.text || '');
      const curDate = parseDate(curText);
      if (curDate) {
        const nextOpt = opts.find(o => {
          const d = parseDate(o.text || '');
          return d && d > curDate;
        });
        if (nextOpt) {
          sel.value = nextOpt.value;
          sel.dispatchEvent(new Event('change', { bubbles: true }));
          return true;
        }
      }
    }

    // Cách 2: Dropdown tự chế (MUI / AntD / div select)
    const allEls = Array.from(document.querySelectorAll('div, button, span, input'));
    const trigger = allEls.find(el => {
      const txt = (el.textContent || el.value || '').trim();
      return weekRegex.test(txt) && txt.length < 40 && el.children.length === 0;
    });
    if (!trigger) return false;

    const curDate = parseDate(trigger.textContent || trigger.value || '');
    trigger.click();

    setTimeout(() => {
      const items = Array.from(document.querySelectorAll('li, [role="option"], .MuiMenuItem-root, .ant-select-item-option, div'))
        .filter(el => {
          const t = (el.textContent || '').trim();
          return weekRegex.test(t) && t.length < 40 && el !== trigger;
        });

      let target = null;
      let minDiff = Infinity;
      for (const item of items) {
        const d = parseDate(item.textContent || '');
        if (d && curDate && d > curDate) {
          const diff = d - curDate;
          if (diff < minDiff) {
            minDiff = diff;
            target = item;
          }
        }
      }
      if (target) target.click();
    }, 300);

    return true;
  }

  window.HcmuteParser = {
    parseCurrentPage,
    parseSchedules,
    parseExams,
    parseMarks,
    parseInfo,
    selectNextWeekSchedule,
    parseLmsMy: () => parseLmsMyFromDoc(document),
    fetchLmsDataAsync,
    extractMeetLinksFromHtml
  };
})();