/**
 * HCMUTE Online Portal DOM Parser (2026-2027)
 * Tự động bóc tách dữ liệu từ:
 *  - /student/schedules (Thời khóa biểu)
 *  - /student/exam      (Lịch thi)
 *  - /student/marks     (Kết quả học tập)
 */
const HcmuteParser = {
  /**
   * 1. Bóc tách Thời khóa biểu (https://online.hcmute.edu.vn/student/schedules)
   */
  parseSchedules(doc = document) {
    const table = doc.querySelector('#psc-table-head');
    if (!table) return { weekRange: '', items: [] };

    // Lấy tuần đang chọn (VD: "14/12/2026-20/12/2026")
    const selectEl = doc.querySelector('.MuiSelect-select');
    const weekRange = selectEl ? selectEl.textContent.trim() : '';

    const items = [];
    const rows = table.querySelectorAll('tbody tr');
    rows.forEach((tr, dayIdx) => {
      const blocks = tr.querySelectorAll('.DetailSchedule');
      blocks.forEach((block) => {
        const text = block.innerText || block.textContent || '';
        const getField = (label) => {
          const m = text.match(new RegExp(`${label}:\\s*([^\\n]+)`, 'i'));
          return m ? m[1].trim() : '';
        };
        const monRaw = getField('Môn');
        const codeMatch = monRaw.match(/\(([^)]+)\)/);
        items.push({
          dayIndex: dayIdx, // 0 = Thứ 2 ... 6 = Chủ nhật
          subject: monRaw.replace(/\([^)]+\)/, '').trim(),
          code: codeMatch ? codeMatch[1].trim() : '',
          periods: getField('Tiết'),
          room: getField('Phòng'),
          lecturer: getField('GV'),
          weekRange
        });
      });
    });

    return { weekRange, items };
  },

  /**
   * 2. Bóc tách Lịch thi (https://online.hcmute.edu.vn/student/exam)
   */
  parseExams(doc = document) {
    const container = doc.querySelector('#ExamDetailToYearAndTerm');
    if (!container) return [];

    // Ưu tiên bảng đầu tiên ("Lịch chưa thi") nếu có, tránh trùng với bảng "Tất cả"
    const tables = container.querySelectorAll('.psc-table table');
    const targetTable = tables[0];
    if (!targetTable) return [];

    const exams = [];
    const rows = targetTable.querySelectorAll('tbody tr');
    rows.forEach((tr) => {
      const tds = tr.querySelectorAll('td');
      if (tds.length < 11) return;
      const clean = (i) => (tds[i]?.textContent || '').trim();
      const timeRaw = clean(5); // VD: "07g30"
      const timeNormalized = timeRaw.replace('g', ':'); // -> "07:30"

      exams.push({
        subject: clean(0),
        credits: parseInt(clean(1), 10) || 0,
        sbd: clean(2),
        attempt: clean(3),
        date: clean(4),          // DD/MM/YYYY
        time: timeNormalized,    // HH:mm
        timeRaw,                 // HHghh
        room: clean(6),
        location: clean(7),
        format: clean(8),
        examType: clean(9),
        note: clean(10),
        isUpcoming: tr.classList.contains('psc_ExamSapToi')
      });
    });

    return exams;
  },

  /**
   * 3. Bóc tách Kết quả học tập (https://online.hcmute.edu.vn/student/marks)
   */
  parseMarks(doc = document) {
    const container = doc.querySelector('#MarkDetail');
    if (!container) return { subjects: [], summary: {} };

    const subjects = [];
    const summary = {
      semesterCreditsPassed: null,
      semesterGpa10: '',
      semesterGpa4: '',
      totalCreditsAccumulated: null,
      totalGpa10: '',
      totalGpa4: ''
    };

    let currentYear = '';
    let currentTerm = '';

    const rows = container.querySelectorAll('table tbody tr');
    rows.forEach((tr) => {
      const tds = tr.querySelectorAll('td');

      // Dòng tiêu đề nhóm (Điểm chuyển/Miễn, Năm học, Học kỳ)
      if (tds.length === 1 && tds[0].hasAttribute('colspan')) {
        const txt = (tds[0].textContent || '').trim();
        if (!txt) return;
        if (txt.includes('Điểm chuyển/Miễn')) {
          currentYear = 'Miễn/Chuyển';
          currentTerm = 'R';
        } else if (txt.includes('Năm học:')) {
          currentYear = txt.replace('Năm học:', '').trim();
        } else if (txt.includes('Học kỳ:')) {
          currentTerm = txt.replace('Học kỳ:', '').trim();
        }
        return;
      }

      // Dòng tổng kết (2 ô colspan=3 và colspan=7)
      if (tds.length === 2 && tds[0].getAttribute('colspan') === '3') {
        const left = tds[0].textContent || '';
        const right = tds[1].textContent || '';
        const extract = (str, re) => {
          const m = str.match(re);
          return m ? m[1].trim() : '';
        };
        summary.semesterCreditsPassed = parseInt(extract(left, /Số tín chỉ đạt học kỳ:\s*(\d+)/i), 10) || 0;
        summary.semesterGpa10 = extract(left, /Điểm TB học kỳ\(Hệ 10\):\s*([^\n]+)/i);
        summary.semesterGpa4 = extract(left, /Điểm TB học kỳ\(Hệ 4\):\s*([^\n]+)/i);
        summary.totalCreditsAccumulated = parseInt(extract(right, /Tổng số tín chỉ tích luỹ:\s*(\d+)/i), 10) || 0;
        summary.totalGpa10 = extract(right, /Điểm TB tích luỹ\(Hệ 10\):\s*([^\n]+)/i);
        summary.totalGpa4 = extract(right, /Điểm TB tích luỹ\(Hệ 4\):\s*([^\n]+)/i);
        return;
      }

      // Dòng môn học chuẩn (10 cột)
      if (tds.length === 10) {
        const clean = (i) => (tds[i]?.textContent || '').replace(/\*/g, '').trim();
        const hasPassIcon = !!tds[7].querySelector('[data-testid="CheckCircleIcon"]');
        subjects.push({
          stt: parseInt(clean(0), 10) || 0,
          code: clean(1),
          name: clean(2),
          credits: parseInt(clean(3), 10) || 0,
          score10: clean(4),
          score4: clean(5),
          letter: clean(6),
          passed: hasPassIcon,
          note: clean(8),
          year: currentYear,
          term: currentTerm
        });
      }
    });

    return { subjects, summary };
  },

  /**
   * 4. Tự động nhận diện trang hiện tại và trả JSON cho Android WebView bridge
   */
  parseCurrentPage() {
    const host = (window.location.hostname || '').toLowerCase();
    const path = window.location.pathname || '';
    if (host.includes('lms.hcmute.edu.vn')) {
      if (path.includes('/login')) {
        return { type: 'lms_login_required', data: null };
      }
      return { type: 'lms', data: this.parseLmsMy() };
    }
    if (path.includes('/login')) {
      return { type: 'login_required', data: null };
    }
    if (path.includes('/info')) {
      return { type: 'info', data: this.parseInfo() };
    }
    if (path.includes('/schedules')) {
      return { type: 'schedules', data: this.parseSchedules() };
    }
    if (path.includes('/exam')) {
      return { type: 'exams', data: this.parseExams() };
    }
    if (path.includes('/marks')) {
      return { type: 'marks', data: this.parseMarks() };
    }
    return { type: 'unknown', data: null };
  },

  /**
   * 5. Bóc tách thông tin sinh viên (/student/info)
   */
  parseInfo() {
    const result = { name: '', mssv: '', className: '', academicYear: '' };
    const rows = document.querySelectorAll('table tr');
    rows.forEach(tr => {
      const cells = tr.querySelectorAll('td');
      if (cells.length >= 2) {
        const label = (cells[0].innerText || '').trim().toLowerCase();
        const val = (cells[1].innerText || '').trim();
        if (label === 'họ tên') result.name = val;
        else if (label === 'mã sinh viên') result.mssv = val;
        else if (label === 'lớp sinh viên') result.className = val;
        else if (label === 'niên khóa') result.academicYear = val;
      }
    });
    return result;
  },

  /**
   * 6. Bóc tách DOM trang Moodle Dashboard (https://lms.hcmute.edu.vn/my/)
   */
  parseLmsMy(doc = document) {
    const cleanText = (el) => {
      if (!el) return '';
      const clone = el.cloneNode(true);
      clone.querySelectorAll('.sr-only, .visually-hidden, .accesshide').forEach(n => n.remove());
      return (clone.textContent || '').replace(/\s+/g, ' ').trim();
    };

    const userEl = doc.querySelector('.usertext, .usermenu .userbutton span.mr-1, [data-userid] .userinitials');
    const userName = userEl ? cleanText(userEl) : '';

    const courseMap = new Map();
    const cardSelectors = [
      '.dashboard-card',
      '.course-listitem',
      '.coursebox',
      '[data-region="course-content"] .card'
    ];
    const cards = doc.querySelectorAll(cardSelectors.join(','));

    cards.forEach(card => {
      const linkEl = card.querySelector('a[href*="/course/view.php?id="]');
      if (!linkEl) return;
      const href = linkEl.getAttribute('href') || '';
      const idMatch = href.match(/[?&]id=(\d+)/);
      if (!idMatch) return;
      const id = idMatch[1];
      if (courseMap.has(id)) return;

      const nameEl = card.querySelector('.coursename, [data-region="course-name"], .multiline, h3, h4, h5');
      let name = cleanText(nameEl) || cleanText(linkEl);
      name = name.replace(/^Course name\s*/i, '').replace(/^Tên khóa học\s*/i, '').trim();
      if (!name) return;

      const catEl = card.querySelector('.categoryname, .text-muted.muted, [data-region="course-category"]');
      const category = cleanText(catEl);

      let progress = null;
      const barEl = card.querySelector('.progress-bar, [aria-valuenow]');
      if (barEl && barEl.getAttribute('aria-valuenow') !== null) {
        const val = parseFloat(barEl.getAttribute('aria-valuenow'));
        if (!isNaN(val)) progress = Math.max(0, Math.min(100, Math.round(val)));
      } else {
        const pctMatch = (card.textContent || '').match(/(\d{1,3})\s*%/);
        if (pctMatch) progress = Math.max(0, Math.min(100, parseInt(pctMatch[1], 10)));
      }

      let code = '';
      const codeMatch = name.match(/\[([^\]]+)\]/);
      if (codeMatch) {
        code = codeMatch[1].trim();
      } else {
        const shortMatch = name.match(/\b([A-Z]{2,6}\d{4,7}[A-Z0-9_]*)\b/);
        if (shortMatch) code = shortMatch[1].trim();
      }

      courseMap.set(id, {
        id,
        name,
        code,
        category,
        progress,
        url: `https://lms.hcmute.edu.vn/course/view.php?id=${id}`,
        gradesUrl: `https://lms.hcmute.edu.vn/grade/report/user/index.php?id=${id}`
      });
    });

    // Fallback: collect unique course links if dashboard cards were not rendered
    if (courseMap.size === 0) {
      doc.querySelectorAll('a[href*="/course/view.php?id="]').forEach(a => {
        const href = a.getAttribute('href') || '';
        const idMatch = href.match(/[?&]id=(\d+)/);
        if (!idMatch) return;
        const id = idMatch[1];
        if (id === '1' || courseMap.has(id)) return;
        const name = cleanText(a);
        if (!name || name.length < 3 || /^trang chủ|home|site home$/i.test(name)) return;
        const codeMatch = name.match(/\[([^\]]+)\]/);
        courseMap.set(id, {
          id,
          name,
          code: codeMatch ? codeMatch[1].trim() : '',
          category: '',
          progress: null,
          url: `https://lms.hcmute.edu.vn/course/view.php?id=${id}`,
          gradesUrl: `https://lms.hcmute.edu.vn/grade/report/user/index.php?id=${id}`
        });
      });
    }

    const events = [];
    const seenEvents = new Set();
    doc.querySelectorAll('[data-region="event-list-item"], .block_calendar_upcoming .event, .block_timeline .event-name-container').forEach(ev => {
      const linkEl = ev.querySelector('a[href]');
      const titleEl = ev.querySelector('.event-name, h6, a[href]');
      const title = cleanText(titleEl);
      if (!title) return;
      const url = linkEl ? (linkEl.href || linkEl.getAttribute('href') || '') : '';
      const key = `${title}|${url}`;
      if (seenEvents.has(key)) return;
      seenEvents.add(key);

      const timeEl = ev.querySelector('.date, small.text-right, .event-time, time');
      const courseEl = ev.querySelector('.text-truncate, small');
      events.push({
        title,
        courseName: courseEl ? cleanText(courseEl) : '',
        timeText: timeEl ? cleanText(timeEl) : '',
        timestamp: 0,
        url: url.startsWith('http') ? url : (url ? `https://lms.hcmute.edu.vn${url.startsWith('/') ? '' : '/'}${url}` : 'https://lms.hcmute.edu.vn/my/'),
        type: /quiz|trắc nghiệm|kiểm tra/i.test(title) ? 'quiz' : (/assign|bài tập|nộp/i.test(title) ? 'assignment' : 'event')
      });
    });

    return {
      userName,
      courses: Array.from(courseMap.values()),
      events
    };
  },

  /**
   * 7. Lấy dữ liệu LMS ưu tiên qua Moodle AJAX service (sesskey), fallback DOM
   */
  async fetchLmsDataAsync() {
    const domData = this.parseLmsMy(document);
    let courses = domData.courses || [];
    let events = domData.events || [];
    let userName = domData.userName || '';

    try {
      const sesskey = (window.M && window.M.cfg && window.M.cfg.sesskey) ? window.M.cfg.sesskey : '';
      if (sesskey) {
        const nowSec = Math.floor(Date.now() / 1000) - 86400;
        const payload = [
          {
            index: 0,
            methodname: 'core_course_get_enrolled_courses_by_timeline_classification',
            args: {
              offset: 0,
              limit: 0,
              classification: 'all',
              sort: 'fullname'
            }
          },
          {
            index: 1,
            methodname: 'core_calendar_get_action_events_by_timesort',
            args: {
              limitnum: 20,
              timesortfrom: nowSec,
              limittononsuspendedevents: true
            }
          }
        ];

        const resp = await fetch(`/lib/ajax/service.php?sesskey=${encodeURIComponent(sesskey)}`, {
          method: 'POST',
          credentials: 'same-origin',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify(payload)
        });

        if (resp.ok) {
          const json = await resp.json();
          if (Array.isArray(json)) {
            const cRes = json[0];
            if (cRes && !cRes.error && cRes.data && Array.isArray(cRes.data.courses) && cRes.data.courses.length > 0) {
              courses = cRes.data.courses.map(c => ({
                id: String(c.id),
                name: (c.fullname || c.shortname || '').trim(),
                code: (c.shortname || '').trim(),
                category: (c.coursecategory || '').trim(),
                progress: (typeof c.progress === 'number' && !isNaN(c.progress)) ? Math.round(c.progress) : null,
                url: c.viewurl || `https://lms.hcmute.edu.vn/course/view.php?id=${c.id}`,
                gradesUrl: `https://lms.hcmute.edu.vn/grade/report/user/index.php?id=${c.id}`
              }));
            }

            const eRes = json[1];
            if (eRes && !eRes.error && eRes.data && Array.isArray(eRes.data.events) && eRes.data.events.length > 0) {
              events = eRes.data.events.map(ev => {
                const mod = (ev.modulename || '').toLowerCase();
                return {
                  title: (ev.name || ev.activityname || '').trim(),
                  courseName: (ev.course && (ev.course.fullname || ev.course.shortname)) ? (ev.course.fullname || ev.course.shortname) : '',
                  timeText: (ev.formattedtime || '').replace(/<[^>]+>/g, ' ').replace(/\s+/g, ' ').trim(),
                  timestamp: (ev.timesort || ev.timestart || 0) * 1000,
                  url: ev.url || (ev.action && ev.action.url) || 'https://lms.hcmute.edu.vn/my/',
                  type: mod.includes('quiz') ? 'quiz' : (mod.includes('assign') ? 'assignment' : 'event')
                };
              });
            }
          }
        }
      }
    } catch (e) {
      // Fall back cleanly to DOM-parsed data
    }

    return {
      type: 'lms',
      data: { userName, courses, events }
    };
  }
};

// Gắn lên window để Android WebView evaluateJavascript gọi trực tiếp
if (typeof window !== 'undefined') {
  window.HcmuteParser = HcmuteParser;
}
