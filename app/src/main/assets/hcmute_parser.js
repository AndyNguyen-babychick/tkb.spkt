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
    const path = window.location.pathname || '';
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

// Gắn lên window để Android WebView evaluateJavascript gọi trực tiếp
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
  }
};

// Gắn lên window để Android WebView evaluateJavascript gọi trực tiếp
if (typeof window !== 'undefined') {
  window.HcmuteParser = HcmuteParser;
}
