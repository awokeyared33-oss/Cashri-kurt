package com.example.data.qr

/**
 * Generates the self-contained, zero-dependency, offline-ready HTML/CSS/JS customer menu web app
 * served directly from the Cashier Android device at `GET /menu?v=1&biz=...&tid=...&qv=...&sig=...`.
 *
 * Customers simply scan the QR code with their normal phone camera and browser — NO app install,
 * NO internet, and NO cloud services required.
 *
 * Security:
 * - Zero prices or totals are ever submitted to the server; only `{productId, quantity, cookingStyle, specialNotes}`.
 * - All menu text is rendered via safe DOM `textContent` (never unsafe `innerHTML` injection).
 * - Uses per-order CSPRNG/UUID idempotency key to prevent duplicate submissions on shaky Wi-Fi.
 */
object QrMenuWebPageBuilder {

  fun buildHtml(
    businessName: String,
    tableName: String,
  ): String {
    val safeBiz = escapeHtml(businessName.ifBlank { "Kurt & Jambo Restaurant" })
    val safeTable = escapeHtml(tableName.ifBlank { "Table" })
    return """<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8"/>
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1"/>
<title>$safeBiz — $safeTable</title>
<style>
  :root{--blue:#173A8A;--navy:#101D46;--bg:#F7F9FC;--card:#FFFFFF;--text:#17213A;--muted:#7C8496;--border:#E8ECF3;--ok:#1DAD78;--warn:#E9A23B;--danger:#E05252}
  *{box-sizing:border-box;font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif}
  body{margin:0;background:var(--bg);color:var(--text);padding-bottom:96px}
  header{background:var(--navy);color:#fff;padding:16px 16px 14px;position:sticky;top:0;z-index:20}
  header h1{margin:0;font-size:19px;font-weight:700}
  header p{margin:4px 0 0;font-size:13px;opacity:.85}
  .wrap{max-width:600px;margin:0 auto;padding:12px}
  .card{background:var(--card);border:1px solid var(--border);border-radius:14px;padding:14px;margin-bottom:12px}
  .badge{display:inline-block;padding:4px 10px;border-radius:999px;font-size:11px;font-weight:700;background:#EAF1FF;color:var(--blue)}
  .badge-ok{background:#E6F7F0;color:var(--ok)}
  .badge-warn{background:#FDF4E4;color:#A86A08}
  .badge-err{background:#FCECEC;color:var(--danger)}
  input,textarea,button{font-size:15px}
  input,textarea{width:100%;padding:10px 12px;border:1px solid var(--border);border-radius:10px;margin-top:6px;background:#fff;color:var(--text)}
  .btn{width:100%;border:0;border-radius:12px;padding:13px;font-weight:700;background:var(--blue);color:#fff;cursor:pointer;min-height:48px}
  .btn:disabled{opacity:.5}
  .btn-sec{background:#EAF1FF;color:var(--blue)}
  .tabs{display:flex;gap:8px;overflow-x:auto;padding-bottom:6px;margin-bottom:8px}
  .tab{white-space:nowrap;padding:8px 14px;border-radius:999px;border:1px solid var(--border);background:#fff;color:var(--muted);font-weight:600;cursor:pointer;min-height:40px}
  .tab.active{background:var(--blue);color:#fff;border-color:var(--blue)}
  .item{display:flex;gap:12px;align-items:flex-start}
  .item img{width:68px;height:68px;object-fit:cover;border-radius:10px;border:1px solid var(--border);flex-shrink:0}
  .item-body{flex:1;min-width:0}
  .price{color:var(--blue);font-weight:700;font-size:15px;margin-top:4px}
  .stepper{display:flex;align-items:center;gap:8px;margin-top:8px}
  .stepper button{width:38px;height:38px;border-radius:10px;border:1px solid var(--border);background:#fff;font-weight:700;color:var(--blue);cursor:pointer}
  .bar{position:fixed;bottom:0;left:0;right:0;background:#fff;border-top:1px solid var(--border);padding:10px 16px;z-index:30}
  .bar-inner{max-width:600px;margin:0 auto;display:flex;align-items:center;gap:12px}
  .muted{color:var(--muted);font-size:13px}
  .err{color:var(--danger);font-size:13px;margin-top:6px}
  .hide{display:none!important}
</style>
</head>
<body>
<header>
  <h1>$safeBiz</h1>
  <p>$safeTable &bull; Offline Table Ordering</p>
</header>
<div class="wrap">
  <div id="msg" class="card hide"></div>

  <div id="regCard" class="card">
    <span class="badge">Welcome</span>
    <h2 style="margin:8px 0 4px;font-size:17px">Start Your Table Order</h2>
    <p class="muted" style="margin:0 0 8px">No app needed. Pay at the Cashier or ask your Waiter.</p>
    <input id="custName" type="text" maxlength="60" placeholder="Your name"/>
    <input id="custPhone" type="tel" maxlength="20" placeholder="Phone number (optional, helps remember orders)"/>
    <div style="height:10px"></div>
    <button class="btn" id="startBtn" type="button">Continue to Menu</button>
    <div id="regErr" class="err"></div>
  </div>

  <div id="menuArea" class="hide">
    <div id="statusCard" class="card hide"></div>
    <div class="tabs" id="catTabs"></div>
    <div id="menuList"></div>
    <div class="card">
      <label class="muted" for="orderNotes">Special instructions for the kitchen</label>
      <textarea id="orderNotes" rows="2" maxlength="200" placeholder="Less ice, extra spicy, allergies..."></textarea>
    </div>
  </div>
</div>

<div id="orderBar" class="bar hide">
  <div class="bar-inner">
    <div style="flex:1">
      <div id="barCount" style="font-weight:700;font-size:14px">0 items</div>
      <div id="barTotal" class="muted">Server confirms final price</div>
    </div>
    <button class="btn" id="submitBtn" style="width:auto;padding:12px 20px" type="button">Place Order</button>
  </div>
</div>

<script>
(function(){
  const qs = new URLSearchParams(window.location.search);
  const biz = qs.get('biz') || '';
  const tid = qs.get('tid') || '';
  const qv = Number(qs.get('qv') || '0');
  const sig = qs.get('sig') || '';
  const storeKey = 'kj_sess_' + biz;
  const orderKey = 'kj_last_order_' + biz + '_' + tid;

  let sessionToken = localStorage.getItem(storeKey) || '';
  let menuItems = [];
  let activeCat = 'ALL';
  let cart = {};
  let pendingIdempKey = '';
  let activeOrderId = localStorage.getItem(orderKey) || '';
  let pollTimer = null;

  const ${'$'} = (id) => document.getElementById(id);

  function showMsg(text, isErr){
    const el = ${'$'}('msg');
    el.textContent = text;
    el.className = 'card ' + (isErr ? 'badge-err' : 'badge-ok');
  }

  function makeUuid(){
    if (window.crypto && crypto.randomUUID) return crypto.randomUUID();
    return 'ord-' + Date.now() + '-' + Math.random().toString(16).slice(2) + '-' + Math.random().toString(16).slice(2);
  }

  async function apiJson(url, opts){
    const res = await fetch(url, opts);
    const data = await res.json().catch(()=>({error:'INVALID_JSON',message:'Invalid server response'}));
    if (!res.ok) throw {status:res.status, data};
    return data;
  }

  async function handshake(name, phone){
    const payload = {
      businessId: biz, tableId: tid, qrVersion: qv, sig: sig,
      existingSessionToken: sessionToken || null,
      customerName: name || '', customerPhone: phone || ''
    };
    const data = await apiJson('/api/qr/v1/session', {
      method:'POST', headers:{'Content-Type':'application/json'}, body:JSON.stringify(payload)
    });
    sessionToken = data.sessionToken;
    localStorage.setItem(storeKey, sessionToken);
    if (data.isReturningCustomer && data.customerName) {
      showMsg('Welcome back, ' + data.customerName + '! Previous orders: ' + data.previousOrderCount, false);
    }
    ${'$'}('regCard').classList.add('hide');
    ${'$'}('menuArea').classList.remove('hide');
    ${'$'}('orderBar').classList.remove('hide');
    await loadMenu();
    if (activeOrderId) startPolling(activeOrderId);
  }

  async function loadMenu(){
    const q = new URLSearchParams({biz, tid, qv:String(qv), sig}).toString();
    const data = await apiJson('/api/qr/v1/menu?' + q);
    menuItems = data.items || [];
    renderCats();
    renderMenu();
  }

  function renderCats(){
    const cats = ['ALL'];
    menuItems.forEach(m => { if (m.categoryName && !cats.includes(m.categoryName)) cats.push(m.categoryName); });
    const wrap = ${'$'}('catTabs');
    wrap.textContent = '';
    cats.forEach(c => {
      const btn = document.createElement('button');
      btn.type = 'button';
      btn.className = 'tab' + (activeCat === c ? ' active' : '');
      btn.textContent = c === 'ALL' ? 'All' : c;
      btn.onclick = () => { activeCat = c; renderCats(); renderMenu(); };
      wrap.appendChild(btn);
    });
  }

  function renderMenu(){
    const list = ${'$'}('menuList');
    list.textContent = '';
    const filtered = activeCat === 'ALL' ? menuItems : menuItems.filter(m => m.categoryName === activeCat);
    if (!filtered.length){
      const empty = document.createElement('div');
      empty.className = 'card muted';
      empty.textContent = 'No menu items available right now.';
      list.appendChild(empty);
      return;
    }
    filtered.forEach(item => {
      const card = document.createElement('div');
      card.className = 'card item';
      if (item.imageUrl){
        const img = document.createElement('img');
        img.src = item.imageUrl;
        img.alt = item.nameEnglish;
        card.appendChild(img);
      }
      const body = document.createElement('div');
      body.className = 'item-body';
      const title = document.createElement('div');
      title.style.fontWeight = '700';
      title.textContent = item.nameEnglish;
      body.appendChild(title);
      if (item.descriptionEnglish){
        const desc = document.createElement('div');
        desc.className = 'muted';
        desc.textContent = item.descriptionEnglish;
        body.appendChild(desc);
      }
      const price = document.createElement('div');
      price.className = 'price';
      price.textContent = Number(item.sellingPriceEtb).toFixed(2) + ' ' + (item.currencyCode || 'ETB');
      body.appendChild(price);

      if (!item.inStock){
        const st = document.createElement('span');
        st.className = 'badge badge-err';
        st.style.marginTop = '6px';
        st.textContent = 'Out of Stock';
        body.appendChild(st);
      } else {
        const stp = document.createElement('div');
        stp.className = 'stepper';
        const cur = cart[item.productId]?.qty || 0;
        const minus = document.createElement('button');
        minus.type = 'button'; minus.textContent = '-';
        minus.onclick = () => updateQty(item, Math.max(0, cur - 1));
        const val = document.createElement('span');
        val.style.minWidth = '24px'; val.style.textAlign = 'center'; val.style.fontWeight = '700';
        val.textContent = String(cur);
        const plus = document.createElement('button');
        plus.type = 'button'; plus.textContent = '+';
        plus.onclick = () => updateQty(item, cur + 1);
        stp.appendChild(minus); stp.appendChild(val); stp.appendChild(plus);
        body.appendChild(stp);
        if (cur > 0){
          const pref = document.createElement('input');
          pref.placeholder = 'Cooking preference / note';
          pref.maxLength = 120;
          pref.value = cart[item.productId]?.notes || '';
          pref.oninput = (e) => { if (cart[item.productId]) cart[item.productId].notes = e.target.value; };
          body.appendChild(pref);
        }
      }
      card.appendChild(body);
      list.appendChild(card);
    });
    updateBar();
  }

  function updateQty(item, qty){
    pendingIdempKey = '';
    if (qty <= 0) delete cart[item.productId];
    else cart[item.productId] = { item, qty, notes: cart[item.productId]?.notes || '' };
    renderMenu();
  }

  function updateBar(){
    let count = 0; let est = 0; let curCode = 'ETB';
    Object.values(cart).forEach(c => {
      count += c.qty;
      est += c.qty * Number(c.item.sellingPriceEtb);
      if (c.item && c.item.currencyCode) curCode = c.item.currencyCode;
    });
    ${'$'}('barCount').textContent = count + (count === 1 ? ' item' : ' items');
    ${'$'}('barTotal').textContent = count > 0 ? ('Est. ' + est.toFixed(2) + ' ' + curCode + ' (final confirmed by Cashier)') : 'Select items to order';
    ${'$'}('submitBtn').disabled = count === 0;
  }

  async function submitOrder(){
    const entries = Object.values(cart);
    if (!entries.length) return;
    if (!pendingIdempKey) pendingIdempKey = makeUuid();
    ${'$'}('submitBtn').disabled = true;
    ${'$'}('submitBtn').textContent = 'Sending...';
    try {
      const payload = {
        businessId: biz, tableId: tid, qrVersion: qv, sig: sig,
        sessionToken: sessionToken,
        idempotencyKey: pendingIdempKey,
        customerName: ${'$'}('custName').value.trim(),
        customerPhone: ${'$'}('custPhone').value.trim(),
        notes: ${'$'}('orderNotes').value.trim(),
        items: entries.map(c => ({
          productId: c.item.productId,
          quantity: c.qty,
          weightKg: 0,
          cookingStyle: '',
          specialNotes: c.notes || ''
        }))
      };
      const data = await apiJson('/api/qr/v1/orders', {
        method:'POST', headers:{'Content-Type':'application/json'}, body:JSON.stringify(payload)
      });
      cart = {}; pendingIdempKey = '';
      ${'$'}('orderNotes').value = '';
      activeOrderId = data.orderId;
      localStorage.setItem(orderKey, activeOrderId);
      renderMenu();
      renderOrderStatus(data);
      startPolling(activeOrderId);
      showMsg('Order received! Reference: ' + data.orderId, false);
    } catch (e) {
      showMsg((e.data && e.data.message) || 'Could not send order. Please try again.', true);
    } finally {
      ${'$'}('submitBtn').textContent = 'Place Order';
      updateBar();
    }
  }

  function renderOrderStatus(o){
    const box = ${'$'}('statusCard');
    box.classList.remove('hide');
    box.textContent = '';
    const b = document.createElement('span');
    b.className = 'badge ' + (o.status === 'COMPLETED' ? 'badge-ok' : (o.status === 'CANCELLED' ? 'badge-err' : 'badge-warn'));
    b.textContent = o.status.replace(/_/g, ' ');
    box.appendChild(b);
    const t = document.createElement('div');
    t.style.fontWeight = '700'; t.style.marginTop = '8px';
    const tblPrefix = o.tableName ? (o.tableName + ' • ') : '';
    t.textContent = tblPrefix + 'Order ' + o.orderId + ' • ' + Number(o.totalEtb).toFixed(2) + ' ' + (o.currencyCode || 'ETB');
    box.appendChild(t);
    const p = document.createElement('div');
    p.className = 'muted'; p.style.marginTop = '4px';
    p.textContent = 'Payment: ' + o.paymentStatus + ' (settle with Cashier or Waiter)';
    box.appendChild(p);
  }

  function startPolling(orderId){
    if (pollTimer) clearInterval(pollTimer);
    const poll = async () => {
      try {
        const q = new URLSearchParams({biz, orderId, sessionToken}).toString();
        const o = await apiJson('/api/qr/v1/orders/status?' + q);
        renderOrderStatus(o);
        if (o.status === 'COMPLETED' || o.status === 'CANCELLED') {
          clearInterval(pollTimer); pollTimer = null;
        }
      } catch (_) {}
    };
    poll();
    pollTimer = setInterval(poll, 5000);
  }

  ${'$'}('startBtn').onclick = () => {
    ${'$'}('regErr').textContent = '';
    handshake(${'$'}('custName').value.trim(), ${'$'}('custPhone').value.trim())
      .catch(e => { ${'$'}('regErr').textContent = (e.data && e.data.message) || 'Cannot connect to restaurant server.'; });
  };
  ${'$'}('submitBtn').onclick = submitOrder;

  if (sessionToken) {
    handshake('', '').catch(() => { sessionToken = ''; localStorage.removeItem(storeKey); });
  }
})();
</script>
</body>
</html>"""
  }

  private fun escapeHtml(raw: String): String = buildString(raw.length) {
    for (c in raw) {
      when (c) {
        '<' -> append("&lt;")
        '>' -> append("&gt;")
        '&' -> append("&amp;")
        '"' -> append("&quot;")
        '\'' -> append("&#39;")
        else -> append(c)
      }
    }
  }
}
