const $ = s => document.querySelector(s);
const $$ = s => Array.from(document.querySelectorAll(s));

const progressEl = $('#progress');
const reportEl = $('#report');
const boardResultEl = $('#board-result');

function showProgress(msg) {
  progressEl.textContent = msg;
  progressEl.classList.remove('hidden');
}
function hideProgress() { progressEl.classList.add('hidden'); }

function esc(s) {
  return String(s ?? '').replace(/[&<>"']/g, c => ({
    '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'
  }[c]));
}

// ────────── 状态 ──────────
async function refreshStatus() {
  const el = $('#status');
  try {
    const r = await fetch('/api/status').then(x => x.json());
    if (r.error) {
      el.textContent = '浏览器启动失败：' + r.error;
      el.className = 'status bad';
      return;
    }
    if (r.logged_in) {
      el.textContent = `已登录 · cookie ${r.cookies} 个` +
        (r.amap_set ? ` · 高德Key 已设` : ` · 未设高德Key`);
      el.className = 'status ok';
    } else {
      el.textContent = `未登录 · 请先在命令行运行 python login.py（cookie ${r.cookies} 个）`;
      el.className = 'status bad';
    }
  } catch (e) {
    el.textContent = '无法连接本地服务';
    el.className = 'status bad';
  }
}

// ────────── 评分项渲染 ──────────
function renderItems(items, color) {
  return `<div class="items">` + items.map(it => {
    const ratio = it.weight < 0
      ? Math.max(0, Math.min(1, 1 + it.score / 20))
      : Math.max(0, Math.min(1, it.score / (it.weight > 0 ? it.weight : 10)));
    const pct = (ratio * 100).toFixed(1);
    return `
      <div class="item-row">
        <span class="item-label">${esc(it.name)}</span>
        <span class="item-bar-bg"><span class="item-bar"
          style="width:${pct}%;background:${color}"></span></span>
        <span class="item-score">${Math.round(it.score)}</span>
        <span class="item-reason">${esc(it.reason)}</span>
      </div>`;
  }).join('') + `</div>`;
}

function elevatorText(e) {
  return e === true ? '有电梯' : e === false ? '无电梯' : '电梯未标注';
}

function renderListing(l) {
  const floor = l.floor
    ? `${esc(l.floor)}${l.total_floors ? ' ' + l.total_floors + '层' : ''}`
    : '';
  const detail = [floor, elevatorText(l.elevator)].filter(Boolean).join(' · ');
  const priceCell = l.url
    ? `<a class="l-price" href="${esc(l.url)}" target="_blank" rel="noopener">${l.price} 万 ›</a>`
    : `<span class="l-price">${l.price} 万</span>`;
  return `
    <div class="listing">
      <span class="l-main">${l.area}㎡　${esc(l.rooms)}</span>
      ${priceCell}
      <span class="l-detail">${esc(l.unit_price)} 元/㎡ ${detail ? ' · ' + detail : ''}</span>
    </div>`;
}

function verdictClass(rep) {
  if (rep.verdict === '预算不足' || rep.verdict === '不匹配') return 'bad';
  if (rep.verdict === '数据不足' || rep.verdict === '无电梯房源') return 'mid';
  if (rep.verdict.startsWith('价位偏低估')) return 'good';
  if (rep.gap >= 2) return 'good';
  if (rep.gap >= -5) return 'mid';
  return 'bad';
}

// ────────── 报告 ──────────
function renderReport(rep) {
  const head = `
    <div class="card">
      <h2 style="margin:0 0 4px;font-size:19px">${esc(rep.name)}</h2>
      <div class="meta-line">
        ${esc([rep.district, rep.board].filter(Boolean).join(' · '))}
        ${rep.avg_price ? ' · 均价 ' + Math.round(rep.avg_price) + ' 元/㎡' : ''}
        ${rep.metro_info ? ' · ' + esc(rep.metro_info) : ''}
        ${rep.map_url ? `<a class="map-link" href="${esc(rep.map_url)}" target="_blank" rel="noopener">地图</a>` : ''}
        <span class="tag">置信度 ${esc(rep.confidence)}</span>
        ${rep.poi_ok ? '' : '<span class="tag warn">POI 未取到，板块分部分回退</span>'}
      </div>
    </div>`;

  if (!rep.ok) {
    reportEl.innerHTML = `
      ${head}
      <div class="reject-card">
        <h3>${esc(rep.stage || '查询失败')}</h3>
        <div>${esc(rep.error)}</div>
      </div>`;
    reportEl.classList.remove('hidden');
    return;
  }

  if (rep.rejected || rep.need_data) {
    reportEl.innerHTML = `
      ${head}
      <div class="verdict-card">
        <div class="verdict-top">
          <span class="verdict bad">${rep.rejected ? '✗ 出局' : '⚠ 数据不足'}</span>
        </div>
        <div class="verdict-advice">${esc(rep.reject_reason)}</div>
      </div>
      ${rep.board_items.length ? `
      <div class="card">
        <div class="card-head"><h2>板块分 ${rep.board_score.toFixed(1)}（${esc(rep.board_grade)}）</h2></div>
        ${renderItems(rep.board_items, '#2563eb')}
      </div>` : ''}
      ${rep.product_items.length ? `
      <div class="card">
        <div class="card-head"><h2>产品分 ${rep.product_score.toFixed(1)}</h2></div>
        ${renderItems(rep.product_items, '#7c3aed')}
      </div>` : ''}`;
    reportEl.classList.remove('hidden');
    return;
  }

  const matched = rep.matched.length ? `
    <div class="card">
      <div class="card-head"><h2>预算内房源 共 ${rep.matched_total || rep.matched.length} 套</h2></div>
      ${rep.matched.map(renderListing).join('')}
      ${(rep.matched_total || 0) > rep.matched.length
        ? `<p class="hint">仅展示价格最低的 ${rep.matched.length} 套</p>` : ''}
    </div>` : '';

  const listings = rep.listings.length ? `
    <div class="card">
      <div class="card-head"><h2>在售房源 共 ${rep.listings_total || rep.listings.length} 套</h2></div>
      ${rep.listings.map(renderListing).join('')}
      ${(rep.listings_total || 0) > rep.listings.length
        ? `<p class="hint">仅展示价格最低的 ${rep.listings.length} 套</p>` : ''}
    </div>` : '';

  const gapInfo = rep.safety_line ? `
    <div class="gap-line">
      安全线 ${rep.safety_line.toFixed(0)}（${esc(rep.house_type)}，${esc(rep.bucket_name)}）
      　差值 ${rep.gap >= 0 ? '+' : ''}${rep.gap.toFixed(1)}<br>
      差值只比「板块分 − 安全线」；房子本身行不行看产品分。
    </div>` : '';

  reportEl.innerHTML = `
    ${head}
    <div class="score-hero">
      <div class="score-box board">
        <div class="num">${rep.board_score.toFixed(1)}</div>
        <div class="cap">板块分</div>
        <div class="grade">${esc(rep.board_grade)}</div>
      </div>
      <div class="score-box product">
        <div class="num">${rep.product_score.toFixed(1)}</div>
        <div class="cap">产品分</div>
        <div class="grade" style="background:#f5f3ff;color:#7c3aed">小区自身素质</div>
      </div>
    </div>

    <div class="verdict-card">
      <div class="verdict-top">
        <span class="verdict ${verdictClass(rep)}">${esc(rep.verdict)}</span>
        <span style="color:#6b7280;font-size:13px">预算 ${rep.budget} 万</span>
      </div>
      <div class="verdict-advice">${esc(rep.advice)}</div>
      ${gapInfo}
    </div>

    ${matched}

    <div class="card">
      <div class="card-head"><h2>板块分 ${rep.board_score.toFixed(1)}</h2></div>
      ${renderItems(rep.board_items, '#2563eb')}
    </div>

    <div class="card">
      <div class="card-head"><h2>产品分 ${rep.product_score.toFixed(1)}</h2></div>
      ${renderItems(rep.product_items, '#7c3aed')}
    </div>

    ${listings}`;
  reportEl.classList.remove('hidden');
}

// ────────── 动作 ──────────
async function analyze() {
  const name = $('#name').value.trim();
  const budget = parseFloat($('#budget').value) || 100;
  const elevator = $('#elevator').checked;
  if (!name) { alert('请输入小区名称'); return; }

  $('#go').disabled = true;
  reportEl.classList.add('hidden');
  boardResultEl.classList.add('hidden');
  showProgress(`正在查询「${name}」…`);

  try {
    const fd = new FormData();
    fd.append('name', name);
    fd.append('budget', String(budget));
    fd.append('elevator', elevator ? 'true' : 'false');
    const r = await fetch('/api/analyze', { method: 'POST', body: fd });
    const rep = await r.json();
    renderReport(rep);
    reportEl.scrollIntoView({ behavior: 'smooth', block: 'start' });
  } catch (e) {
    reportEl.innerHTML = `<div class="reject-card"><h3>请求失败</h3>${esc(e)}</div>`;
    reportEl.classList.remove('hidden');
  } finally {
    hideProgress();
    $('#go').disabled = false;
  }
}

async function loadBoard(board) {
  boardResultEl.classList.add('hidden');
  reportEl.classList.add('hidden');
  showProgress(`正在加载板块「${board}」…`);
  try {
    const fd = new FormData();
    fd.append('board', board);
    const res = await fetch('/api/board', { method: 'POST', body: fd }).then(x => x.json());
    if (!res.ok) {
      $('#board-title').textContent = `板块「${board}」`;
      $('#board-list').innerHTML =
        `<div class="reject-card"><h3>加载失败</h3>${esc(res.error)}</div>`;
      boardResultEl.classList.remove('hidden');
      return;
    }
    $('#board-title').textContent = `板块「${res.board}」· ${res.items.length} 个小区`;
    $('#board-list').innerHTML = res.items.map(it => `
      <div class="board-row" data-name="${esc(it.name)}">
        <span class="b-score">${it.score != null ? it.score.toFixed(1) : '—'}</span>
        <span>${esc(it.name)}</span>
        <span class="b-price">${it.price ? esc(it.price) + ' 元/㎡' : '均价未知'}</span>
      </div>`).join('');
    boardResultEl.classList.remove('hidden');
    boardResultEl.scrollIntoView({ behavior: 'smooth', block: 'start' });
  } catch (e) {
    alert('加载失败：' + e);
  } finally {
    hideProgress();
  }
}

async function saveKey() {
  const key = $('#amapkey').value.trim();
  const btn = $('#savekey');
  btn.disabled = true;
  btn.textContent = '测试中…';
  try {
    const fd = new FormData();
    fd.append('key', key);
    const r = await fetch('/api/amap_key', { method: 'POST', body: fd }).then(x => x.json());
    if (r.ok) {
      $('#keystate').textContent = r.msg;
      $('#keystate').className = 'tag ok';
    } else {
      $('#keystate').textContent = r.error;
      $('#keystate').className = 'tag warn';
    }
  } finally {
    btn.disabled = false;
    btn.textContent = '保存并测试';
    refreshStatus();
  }
}

// ────────── 绑定 ──────────
$('#go').addEventListener('click', analyze);
$('#name').addEventListener('keydown', e => { if (e.key === 'Enter') analyze(); });
$('#savekey').addEventListener('click', saveKey);
$$('.quick button').forEach(b =>
  b.addEventListener('click', () => { $('#budget').value = b.dataset.v; }));
$$('.chip').forEach(b =>
  b.addEventListener('click', () => loadBoard(b.dataset.board)));
$('#board-list').addEventListener('click', e => {
  const row = e.target.closest('.board-row');
  if (!row) return;
  $('#name').value = row.dataset.name;
  analyze();
});

refreshStatus();
setInterval(refreshStatus, 30000);
