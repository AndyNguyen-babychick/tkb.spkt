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

  function parseSchedules() {
    const items = [];
    const weekRangeEl = document.querySelector('.week-range, .current-week, h3, h4');
    const weekRange = weekRangeEl ? cleanText(weekRangeEl.textContent) : '';
    document.querySelectorAll('table tbody tr').forEach(tr => {
      const tds = tr.querySelectorAll('td');
      if (tds.length < 4) return;
      const subject = cleanText(tds[1].textContent);
      if (!subject) return;
      items.push({
        code: cleanText(tds[0].textContent),
        subject,
        periods: cleanText(tds[2].textContent),
        room: cleanText(tds[3].textContent),
        lecturer: tds[4] ? cleanText(tds[4].textContent) : '',
        dayIndex: 0,
        weekRange
      });
    });
    return { type: 'schedules', data: { weekRange, items } };
  }

  function parseExams() {
    const exams = [];
    document.querySelectorAll('table tbody tr').forEach(tr => {
      const tds = tr.querySelectorAll('td');
      if (tds.length < 4) return;
      exams.push({
        subject: cleanText(tds[1].textContent),
        date: cleanText(tds[2].textContent),
        time: cleanText(tds[3].textContent),
        room: tds[4] ? cleanText(tds[4].textContent) : '',
        sbd: tds[5] ? cleanText(tds[5].textContent) : '',
        format: tds[6] ? cleanText(tds[6].textContent) : ''
      });
    });
    return { type: 'exams', data: exams };
  }

  function parseMarks() {
    const subjects = [];
    document.querySelectorAll('table tbody tr').forEach(tr => {
      const tds = tr.querySelectorAll('td');
      if (tds.length < 5) return;
      subjects.push({
        term: 'HK01',
        year: '2026-2027',
        code: cleanText(tds[0].textContent),
        name: cleanText(tds[1].textContent),
        credits: parseFloat(cleanText(tds[2].textContent)) || 0,
        score10: cleanText(tds[3].textContent),
        score4: cleanText(tds[4].textContent),
        letter: tds[5] ? cleanText(tds[5].textContent) : '',
        passed: true
      });
    });
    return { type: 'marks', data: { subjects, summary: null } };
  }

  function parseInfo() {
    const info = {};
    const bodyText = document.body ? document.body.innerText : '';
    const mssvMatch = bodyText.match(/MSSV\s*[:\-]?\s*(\d{6,12})/i);
    if (mssvMatch) info.mssv = mssvMatch[1];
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

  window.HcmuteParser = {
    parseCurrentPage,
    parseSchedules,
    parseExams,
    parseMarks,
    parseInfo,
    parseLmsMy: () => parseLmsMyFromDoc(document),
    fetchLmsDataAsync,
    extractMeetLinksFromHtml
  };
})();