(function () {
  'use strict';

  const API_BASE = window.CLEARPATH_BACKEND_URL || 'https://clearpath-m8dk.onrender.com';
  const TOKEN_KEY = 'clearpath_hosp_jwt';
  const PROFILE_KEY = 'clearpath_hosp_profile';
  const THEME_KEY = 'clearpath_hosp_theme';

  let token = null;
  let profile = null;
  let scope = 'all'; // 'all' | 'mine'
  let activeTab = 'active'; // 'active' | 'recent'
  let soundOn = true;
  let stompClient = null;
  let pollTimer = null;
  let erMap = null;
  let mapLayers = [];
  let knownTripIds = new Set();
  let tripsCache = [];
  let junctionsCache = [];

  const $ = (id) => document.getElementById(id);

  function showToast(msg) {
    const el = $('erToast');
    if (!el) return;
    el.textContent = msg;
    el.classList.add('show');
    clearTimeout(el._t);
    el._t = setTimeout(() => el.classList.remove('show'), 3200);
  }

  function applyTheme(t) {
    const next = t === 'light' ? 'light' : 'dark';
    document.documentElement.setAttribute('data-theme', next);
    try { localStorage.setItem(THEME_KEY, next); } catch (e) {}
    document.querySelectorAll('[data-theme-toggle]').forEach(b => {
      b.textContent = next === 'dark' ? '☀️ Light' : '🌙 Dark';
    });
  }

  function playChime() {
    if (!soundOn) return;
    try {
      const ctx = new (window.AudioContext || window.webkitAudioContext)();
      const o = ctx.createOscillator();
      const g = ctx.createGain();
      o.type = 'triangle';
      o.frequency.setValueAtTime(880, ctx.currentTime);
      o.frequency.setValueAtTime(1046.5, ctx.currentTime + 0.14);
      g.gain.setValueAtTime(0.18, ctx.currentTime);
      g.gain.exponentialRampToValueAtTime(0.001, ctx.currentTime + 0.45);
      o.connect(g); g.connect(ctx.destination);
      o.start(); o.stop(ctx.currentTime + 0.46);
    } catch (e) {}
  }

  function escapeHtml(s) {
    return String(s == null ? '' : s)
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;');
  }

  document.addEventListener('DOMContentLoaded', () => {
    const bl = $('backendLabel');
    if (bl) bl.textContent = API_BASE;

    let initTheme = 'dark';
    try { initTheme = localStorage.getItem(THEME_KEY) || 'dark'; } catch (e) {}
    applyTheme(initTheme);

    document.addEventListener('click', (e) => {
      const tb = e.target.closest && e.target.closest('[data-theme-toggle]');
      if (tb) {
        const cur = document.documentElement.getAttribute('data-theme') === 'light' ? 'light' : 'dark';
        applyTheme(cur === 'dark' ? 'light' : 'dark');
      }
    });

    document.querySelectorAll('.demo-item').forEach(btn => {
      btn.addEventListener('click', () => {
        $('hospCodeInput').value = btn.dataset.code || 'HOSP-101';
        $('hospPassInput').value = 'password123';
      });
    });

    $('hospLoginForm').addEventListener('submit', handleLogin);
    $('scopeAllBtn').addEventListener('click', () => setScope('all'));
    $('scopeMineBtn').addEventListener('click', () => setScope('mine'));
    $('tabActiveBtn').addEventListener('click', () => setTab('active'));
    $('tabRecentBtn').addEventListener('click', () => setTab('recent'));
    $('refreshTripsBtn').addEventListener('click', () => fetchAllData());
    $('soundToggleBtn').addEventListener('click', () => {
      soundOn = !soundOn;
      $('soundToggleBtn').textContent = soundOn ? '🔊 Sound On' : '🔇 Muted';
    });
    $('hospLogoutBtn').addEventListener('click', confirmLogout);

    restoreSession();
  });

  async function restoreSession() {
    const savedTok = localStorage.getItem(TOKEN_KEY);
    const savedProf = localStorage.getItem(PROFILE_KEY);
    if (!savedTok) return;
    try {
      const res = await fetch(API_BASE + '/api/auth/hospital/me', {
        headers: { 'Authorization': 'Bearer ' + savedTok }
      });
      if (res.ok) {
        token = savedTok;
        profile = await res.json();
        enterDashboard();
        return;
      }
    } catch (e) {
      if (savedProf) {
        token = savedTok;
        profile = JSON.parse(savedProf);
        enterDashboard();
        return;
      }
    }
    localStorage.removeItem(TOKEN_KEY);
    localStorage.removeItem(PROFILE_KEY);
  }

  async function handleLogin(e) {
    if (e && e.preventDefault) e.preventDefault();
    const errEl = $('hospLoginError');
    errEl.hidden = true;
    const hospitalCode = ($('hospCodeInput').value || '').trim().toUpperCase();
    const password = $('hospPassInput').value || '';
    const btn = $('hospLoginBtn');
    btn.disabled = true; btn.textContent = 'Signing in…';

    try {
      const res = await fetch(API_BASE + '/api/auth/hospital/login', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ hospitalCode, password })
      });
      const data = await res.json().catch(() => ({}));
      if (!res.ok) {
        errEl.textContent = data.message || data.error || 'Login failed.';
        errEl.hidden = false;
        return;
      }
      token = data.token;
      profile = data.profile;
      localStorage.setItem(TOKEN_KEY, token);
      localStorage.setItem(PROFILE_KEY, JSON.stringify(profile));
      enterDashboard();
    } catch (e) {
      errEl.textContent = 'Cannot reach backend (' + API_BASE + '). Check internet or Render status.';
      errEl.hidden = false;
    } finally {
      btn.disabled = false; btn.textContent = 'Enter ER Console →';
    }
  }

  function enterDashboard() {
    $('hospLoginScreen').style.display = 'none';
    $('hospDashScreen').style.display = '';
    $('hospNameHeader').textContent = profile.hospitalName || 'Hospital ER Console';
    $('hospCodeHeader').textContent = `${profile.hospitalCode || 'HOSP'} · ${profile.city || 'ER Network'}`;
    if (profile.viewAllHospitals) {
      scope = 'all';
      $('scopeMineBtn').style.display = 'none';
    } else {
      $('scopeMineBtn').style.display = '';
    }
    initMap();
    fetchAllData();
    connectWebSocket();
    clearInterval(pollTimer);
    pollTimer = setInterval(() => {
      if (token) fetchAllData();
    }, 5000);
  }

  function setScope(nextScope) {
    scope = nextScope;
    $('scopeAllBtn').classList.toggle('active', scope === 'all');
    $('scopeMineBtn').classList.toggle('active', scope === 'mine');
    fetchTrips();
  }

  function setTab(nextTab) {
    activeTab = nextTab;
    $('tabActiveBtn').classList.toggle('active', activeTab === 'active');
    $('tabRecentBtn').classList.toggle('active', activeTab === 'recent');
    fetchTrips();
  }

  async function fetchAllData() {
    await Promise.all([fetchTrips(), fetchJunctions()]);
  }

  async function fetchTrips() {
    if (!token) return;
    const path = activeTab === 'recent' ? '/api/hospital/trips/recent' : '/api/hospital/trips/active';
    try {
      const res = await fetch(`${API_BASE}${path}?scope=${encodeURIComponent(scope)}`, {
        headers: { 'Authorization': 'Bearer ' + token }
      });
      if (res.status === 401 || res.status === 403) {
        performLogout(`Session rejected by server (HTTP ${res.status}). Please sign in again.`);
        return;
      }
      if (!res.ok) {
        showToast(`Failed to load ER trips (HTTP ${res.status})`);
        return;
      }
      const list = await res.json();
      tripsCache = Array.isArray(list) ? list : [];

      if (activeTab === 'active') {
        tripsCache.forEach(t => {
          if (!knownTripIds.has(t.tripId)) {
            knownTripIds.add(t.tripId);
            if (t.patient && t.patient.severity === 'CRITICAL') {
              playChime();
              showToast(`🚨 Incoming CRITICAL ambulance -> ${t.hospitalName}`);
            }
          }
        });
        updateKpis(tripsCache);
      }
      renderTripsList(tripsCache);
      renderMap(tripsCache);
    } catch (e) {}
  }

  async function fetchJunctions() {
    try {
      const res = await fetch(API_BASE + '/api/junctions');
      if (!res.ok) return;
      junctionsCache = await res.json();
      renderJunctionBadges();
      renderMap(tripsCache);
    } catch (e) {}
  }

  function renderJunctionBadges() {
    const el = $('junctionStrip');
    if (!el) return;
    el.innerHTML = '';
    (junctionsCache || []).forEach(j => {
      const span = document.createElement('span');
      span.className = 'j-pill' + (j.triggered ? ' green' : '');
      span.textContent = j.triggered ? `🟢 ${j.junctionCode} GREEN` : `${j.junctionCode}`;
      el.appendChild(span);
    });
  }

  function updateKpis(trips) {
    $('kpiIncoming').textContent = String(trips.length);
    $('tabActiveCount').textContent = String(trips.length);
    const crits = trips.filter(t => t.patient && t.patient.severity === 'CRITICAL').length;
    $('kpiCritical').textContent = String(crits);
    const ready = trips.filter(t => t.erAcknowledged).length;
    $('kpiReady').textContent = String(ready);

    if (trips.length > 0) {
      const minEta = Math.min(...trips.map(t => t.etaSeconds || 60));
      $('kpiEta').textContent = `~${Math.max(1, Math.round(minEta / 60))} min`;
    } else {
      $('kpiEta').textContent = '—';
    }
  }

  function renderTripsList(trips) {
    const box = $('tripsContainer');
    if (!trips.length) {
      box.innerHTML = activeTab === 'recent'
        ? '<div class="empty-state">No completed ambulance arrivals yet.</div>'
        : '<div class="empty-state">No active ambulances en route right now. Waiting for live dispatch…</div>';
      return;
    }

    box.innerHTML = '';
    trips.forEach(t => {
      const p = t.patient || {};
      const sev = p.severity || 'CRITICAL';
      const etaMin = t.etaSeconds ? Math.max(1, Math.round(t.etaSeconds / 60)) : 1;
      const distKm = typeof t.remainingDistanceKm === 'number' ? t.remainingDistanceKm.toFixed(1) : '—';

      const card = document.createElement('div');
      card.className = `trip-card sev-${escapeHtml(sev)}`;
      card.innerHTML = `
        <div class="trip-top">
          <div>
            <div class="trip-hosp">🏥 ${escapeHtml(t.hospitalName)}</div>
            <div class="trip-sub">${escapeHtml(t.ambulanceType || 'Ambulance')} · Plate <strong>${escapeHtml(t.ambulancePlate || t.driverId)}</strong> · Driver: ${escapeHtml(t.driverName || '—')}</div>
          </div>
          <span class="sev-pill ${escapeHtml(sev)}">${escapeHtml(sev)}</span>
        </div>

        <div class="patient-box">
          <div class="patient-box-title">🔒 Confidential Patient Triage (Hospital ER Only)</div>
          <div class="patient-grid">
            <div><strong>Patient:</strong> ${escapeHtml(p.name || 'Unidentified / Urgent')}</div>
            <div><strong>Age:</strong> ${p.age != null ? escapeHtml(p.age + ' yrs') : 'Not recorded'}</div>
            <div><strong>Condition:</strong> ${escapeHtml(p.condition || 'Emergency')}</div>
            <div><strong>Driver Contact:</strong> ${escapeHtml(t.driverPhone || 'On console')}</div>
          </div>
          ${p.notes ? `<div class="patient-notes"><strong>ER Notes:</strong> ${escapeHtml(p.notes)}</div>` : ''}
        </div>

        <div class="trip-metrics">
          <span class="metric-chip">📍 ${escapeHtml(distKm)} km away</span>
          <span class="metric-chip">⏱ ETA ~${etaMin} min</span>
          <span class="metric-chip">🛣️ ${escapeHtml(t.currentRoadName || t.originRoadName || 'Active Route')}</span>
        </div>
      `;

      if (activeTab === 'active') {
        const ackWrap = document.createElement('div');
        if (t.erAcknowledged) {
          ackWrap.className = 'ack-done';
          ackWrap.textContent = `✓ ER Ready Confirmed (${t.erAckBy || 'Hospital'}): ${t.erBayNote || 'Trauma Bay Ready'}`;
        } else {
          ackWrap.className = 'ack-row';
          const input = document.createElement('input');
          input.type = 'text';
          input.className = 'ack-input';
          input.placeholder = 'Bay note (e.g. Trauma Bay 1 & ICU Team Ready)';
          const btn = document.createElement('button');
          btn.type = 'button';
          btn.className = 'btn-ack-er';
          btn.textContent = '✓ Confirm ER Ready';
          btn.onclick = () => confirmErReady(t.tripId, input.value, btn);
          ackWrap.appendChild(input);
          ackWrap.appendChild(btn);
        }
        card.appendChild(ackWrap);
      }

      box.appendChild(card);
    });
  }

  async function confirmErReady(tripId, bayNote, btn) {
    if (!token) return;
    btn.disabled = true; btn.textContent = 'Confirming…';
    try {
      const res = await fetch(`${API_BASE}/api/hospital/trips/${tripId}/ack`, {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          'Authorization': 'Bearer ' + token
        },
        body: JSON.stringify({ bayNote: bayNote || 'Trauma Bay & ER Team Ready' })
      });
      if (res.ok) {
        showToast('✓ ER confirmation sent live to Ambulance Driver!');
        await fetchTrips();
      }
    } catch (e) {
      btn.disabled = false; btn.textContent = '✓ Confirm ER Ready';
    }
  }

  function initMap() {
    if (erMap || !window.L) return;
    erMap = L.map('erMap').setView([10.815, 78.685], 13);
    L.tileLayer('https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png', { maxZoom: 19 }).addTo(erMap);
    setTimeout(() => erMap && erMap.invalidateSize(), 200);
  }

  function renderMap(trips) {
    if (!erMap || !window.L) return;
    mapLayers.forEach(l => erMap.removeLayer(l));
    mapLayers = [];

    const boundsPts = [];

    (junctionsCache || []).forEach(j => {
      const color = j.triggered ? '#16A34A' : '#F59E0B';
      const icon = L.divIcon({
        className: 'er-j-pin',
        html: `<div style="padding:2px 6px;border-radius:9px;background:${color};color:#fff;font-size:10px;font-weight:800;border:2px solid #fff;box-shadow:0 2px 6px rgba(0,0,0,0.35);white-space:nowrap;">${j.triggered ? j.junctionCode + ' GREEN' : j.junctionCode}</div>`,
        iconSize: [44, 20],
        iconAnchor: [22, 10]
      });
      mapLayers.push(L.marker([j.latitude, j.longitude], { icon }).addTo(erMap).bindPopup(`${j.junctionCode}: ${j.name}`));
    });

    (trips || []).forEach(t => {
      if (Array.isArray(t.routeCoords) && t.routeCoords.length >= 2) {
        mapLayers.push(L.polyline(t.routeCoords, { color: '#E11D48', weight: 4, opacity: 0.85 }).addTo(erMap));
      }
      if (t.currentLat != null && t.currentLon != null) {
        const ambIcon = L.divIcon({
          className: 'er-amb-pin',
          html: '<div style="width:28px;height:28px;border-radius:50%;background:#E11D48;color:#fff;border:3px solid #fff;box-shadow:0 2px 8px rgba(0,0,0,0.45);display:flex;align-items:center;justify-content:center;font-weight:800;font-size:13px;">A</div>',
          iconSize: [28, 28],
          iconAnchor: [14, 14]
        });
        mapLayers.push(L.marker([t.currentLat, t.currentLon], { icon: ambIcon })
          .addTo(erMap)
          .bindPopup(`🚑 ${escapeHtml(t.ambulancePlate || t.driverId)} → ${escapeHtml(t.hospitalName)}`));
        boundsPts.push([t.currentLat, t.currentLon]);
      }
      if (t.hospitalLat != null && t.hospitalLon != null) {
        const hospIcon = L.divIcon({
          className: 'er-hosp-pin',
          html: '<div style="width:28px;height:28px;border-radius:8px;background:#0B5FFF;color:#fff;border:2px solid #fff;box-shadow:0 2px 8px rgba(0,0,0,0.35);display:flex;align-items:center;justify-content:center;font-weight:800;font-size:13px;">H</div>',
          iconSize: [28, 28],
          iconAnchor: [14, 14]
        });
        mapLayers.push(L.marker([t.hospitalLat, t.hospitalLon], { icon: hospIcon })
          .addTo(erMap)
          .bindPopup(`🏥 ${escapeHtml(t.hospitalName)}`));
        boundsPts.push([t.hospitalLat, t.hospitalLon]);
      }
    });

    if (boundsPts.length >= 2) {
      erMap.fitBounds(boundsPts, { padding: [36, 36], maxZoom: 15 });
    } else if (boundsPts.length === 1) {
      erMap.setView(boundsPts[0], 14);
    }
  }

  function connectWebSocket() {
    if (!token || (stompClient && stompClient.connected)) return;
    if (!window.SockJS || !window.Stomp) return;
    const badge = $('wsStatusBadge');
    const txt = $('wsStatusText');
    const socket = new SockJS(API_BASE + '/ws');
    const client = Stomp.over(socket);
    client.debug = null;
    stompClient = client;
    client.connect({ 'Authorization': 'Bearer ' + token }, () => {
      if (!token || stompClient !== client) {
        try { client.disconnect(); } catch (e) {}
        return;
      }
      if (badge) badge.classList.add('live');
      if (txt) txt.textContent = 'LIVE WS';
      client.subscribe('/topic/hospital/trips', () => {
        fetchTrips();
      });
      client.subscribe('/topic/junctions/all', () => {
        fetchJunctions();
      });
    }, () => {
      if (stompClient !== client) return;
      if (badge) badge.classList.remove('live');
      if (txt) txt.textContent = 'POLLING';
    });
  }

  function confirmLogout() {
    $('erDialogOverlay').classList.add('active');
    $('erDialogCancelBtn').onclick = () => $('erDialogOverlay').classList.remove('active');
    $('erDialogConfirmBtn').onclick = () => {
      $('erDialogOverlay').classList.remove('active');
      performLogout();
    };
  }

  function performLogout(errorMessage) {
    clearInterval(pollTimer);
    if (stompClient) { try { stompClient.disconnect(); } catch (e) {} stompClient = null; }
    if (erMap) { try { erMap.remove(); } catch (e) {} erMap = null; }
    token = null;
    profile = null;
    knownTripIds.clear();
    localStorage.removeItem(TOKEN_KEY);
    localStorage.removeItem(PROFILE_KEY);
    $('hospDashScreen').style.display = 'none';
    $('hospLoginScreen').style.display = '';
    const errEl = $('hospLoginError');
    if (errEl) {
      if (errorMessage) {
        errEl.textContent = errorMessage;
        errEl.hidden = false;
      } else {
        errEl.hidden = true;
      }
    }
  }
})();
