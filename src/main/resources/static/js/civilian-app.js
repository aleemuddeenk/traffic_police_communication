/* ═══════════════════════════════════════════════════════════════
   ClearPath — Civilian App (V2V)
   Handles: role chooser, civilian OTP login, civilian dashboard,
            WebSocket alert reception, live map, location sharing.
   All police logic lives in clearpath-app.js (untouched).
═══════════════════════════════════════════════════════════════ */

'use strict';

/* ──────────────────────────────────────────────────────────────
   STATE
─────────────────────────────────────────────────────────────── */
let civToken       = null;
let civProfile     = null;
let civStompClient = null;
let civLocInterval = null;
let civAlertPollInterval = null;
let civWsReconnectTimer  = null;
let civWsConnecting      = false;
let civRefreshingPromise = null;
let civAlertMap    = null;
let civAmbMarker   = null;
let civMeMarker    = null;
let civMyLat       = null;
let civMyLon       = null;
let civActiveAlert = null;    // current alert payload
let civDismissedAlertId = null;

/* ──────────────────────────────────────────────────────────────
   SCREEN NAVIGATION  (global — called from onclick / police code)
─────────────────────────────────────────────────────────────── */
function showRoleChooser() {
  hideAllScreens();
  show('roleChooserScreen');
  // Kick off the canvas animation on the chooser
  if (window.startLoginCanvas) window.startLoginCanvas('loginMapCanvas');
}

function showPoliceLogin() {
  hideAllScreens();
  show('loginScreen');
  // The police canvas was removed from loginScreen pane — no canvas needed here
}

function showCivilianLogin() {
  hideAllScreens();
  show('civilianLoginScreen');
  if (window.startLoginCanvas) window.startLoginCanvas('civLoginMapCanvas');
}

function hideAllScreens() {
  const ids = [
    'roleChooserScreen','loginScreen','homeScreen',
    'dutyScreen','civilianLoginScreen','civilianDashScreen'
  ];
  ids.forEach(id => { const el = document.getElementById(id); if (el) el.style.display = 'none'; });

  const sirenOverlay = document.getElementById('sirenAlertOverlay');
  if (sirenOverlay) {
    sirenOverlay.className = 'siren-alert-container';
    sirenOverlay.style.display = '';
  }
  if (window.stopAmbulanceAlarm) window.stopAmbulanceAlarm();
}

function show(id) {
  const el = document.getElementById(id);
  if (el) el.style.display = '';
}

/* ──────────────────────────────────────────────────────────────
   BOOT — decide first screen
─────────────────────────────────────────────────────────────── */
document.addEventListener('DOMContentLoaded', () => {
  const savedToken = localStorage.getItem('clearpath_token');
  const savedRole  = localStorage.getItem('clearpath_role');

  if (savedToken && savedRole === 'CIVILIAN') {
    civToken   = savedToken;
    civProfile = JSON.parse(localStorage.getItem('clearpath_civ_profile') || '{}');
    launchCivilianDash();
    return;
  }

  if (savedToken && savedRole === 'POLICE') {
    // Police flow handled by clearpath-app.js — it reads the token itself
    // Just make sure we don't show the chooser for returning police officers
    return; // clearpath-app.js DOMContentLoaded fires too and handles this
  }

  showRoleChooser();
});

/* ──────────────────────────────────────────────────────────────
   OTP FLOW (Email OTP via Resend + Phone fallback -> Supabase Auth)
─────────────────────────────────────────────────────────────── */
document.getElementById('civSendOtpBtn')?.addEventListener('click', async () => {
  const email = (document.getElementById('civEmailInput')?.value || '').trim();
  const phone = (document.getElementById('civPhoneInput')?.value || '').trim();
  if (!email && !phone) {
    showCivError('Please enter your email address (or mobile number).');
    return;
  }

  setBtn('civSendOtpBtn', 'Sending…', true);
  hideCivError();

  try {
    const res = await fetch('/api/auth/civilian/send-otp', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ email: email || null, phoneNumber: phone || null })
    });
    const data = await res.json();

    if (!res.ok) {
      showCivError(data.message || 'Could not send verification code. Please try again.');
      setBtn('civSendOtpBtn', 'Send Verification Code', false);
      return;
    }

    // Show OTP step
    const targetDisplay = data.target || email || phone;
    document.getElementById('civOtpPhoneDisplay').textContent = targetDisplay;
    const noticeEl = document.getElementById('civOtpSentNotice');
    if (noticeEl && data.deliveryChannel === 'RESEND_EMAIL') {
      noticeEl.innerHTML = 'Verification code emailed via <strong>Resend</strong> to <strong>' + targetDisplay + '</strong>';
    }
    document.getElementById('civPhoneStep').style.display = 'none';
    document.getElementById('civOtpStep').style.display = '';

    // Show demo OTP only when Resend email delivery isn't configured
    const demoBox = document.getElementById('civDemoOtpBox');
    if (data.demoOtp && demoBox) {
      demoBox.style.display = '';
      document.getElementById('civDemoOtpVal').textContent = data.demoOtp;
    } else if (demoBox) {
      demoBox.style.display = 'none';
    }

    setBtn('civSendOtpBtn', 'Send Verification Code', false);
  } catch (e) {
    showCivError('Network error. Please check your connection.');
    setBtn('civSendOtpBtn', 'Send Verification Code', false);
  }
});

document.getElementById('civVerifyOtpBtn')?.addEventListener('click', async () => {
  const email = (document.getElementById('civEmailInput')?.value || '').trim();
  const phone = (document.getElementById('civPhoneInput')?.value || '').trim();
  const otp   = (document.getElementById('civOtpInput')?.value || '').trim();

  if (!otp || otp.length < 4) { showCivError('Please enter the 6-digit verification code.'); return; }

  setBtn('civVerifyOtpBtn', 'Verifying…', true);
  hideCivError();

  try {
    const res = await fetch('/api/auth/civilian/verify-otp', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ email: email || null, phoneNumber: phone || null, otp })
    });
    const data = await res.json();

    if (!res.ok) {
      showCivError(data.message || 'Invalid verification code. Please try again.');
      setBtn('civVerifyOtpBtn', 'Verify and enter →', false);
      return;
    }

    civToken   = data.token;
    civProfile = data.profile;
    localStorage.setItem('clearpath_token',         civToken);
    localStorage.setItem('clearpath_role',          'CIVILIAN');
    localStorage.setItem('clearpath_auth_provider', data.authProvider || 'CLEARPATH_JWT');
    localStorage.setItem('clearpath_civ_phone',     email || phone || (civProfile && (civProfile.email || civProfile.phoneNumber)) || 'Civilian');
    localStorage.setItem('clearpath_civ_profile',   JSON.stringify(civProfile));
    if (data.refreshToken) {
      localStorage.setItem('clearpath_refresh_token', data.refreshToken);
    }

    setBtn('civVerifyOtpBtn', 'Verify and enter →', false);
    launchCivilianDash();
  } catch (e) {
    showCivError('Network error. Please check your connection.');
    setBtn('civVerifyOtpBtn', 'Verify and enter →', false);
  }
});

function civGoBackToPhone() {
  document.getElementById('civOtpStep').style.display = 'none';
  document.getElementById('civPhoneStep').style.display = '';
  document.getElementById('civDemoOtpBox').style.display = 'none';
  hideCivError();
}

/* ──────────────────────────────────────────────────────────────
   CIVILIAN DASHBOARD
─────────────────────────────────────────────────────────────── */
function launchCivilianDash() {
  hideAllScreens();
  show('civilianDashScreen');
  updateCivStatus('Connecting…', false);

  // Connect WebSocket
  connectCivilianWs();

  // Start location sharing & active-alert REST polling fallback
  startCivilianLocation();
  startCivilianAlertPolling();

  // Logout handlers
  const topLogout = document.getElementById('civLogoutBtn');
  if (topLogout) topLogout.onclick = civilianLogout;
  const bottomLogout = document.getElementById('civBottomLogoutBtn');
  if (bottomLogout) bottomLogout.onclick = civilianLogout;
  const centerLogout = document.getElementById('civCenterLogoutBtn');
  if (centerLogout) centerLogout.onclick = civilianLogout;
  document.getElementById('civDismissAlertBtn').onclick = () => dismissCivAlert(true);

  // Display user email or phone cleanly
  const rawIdent = (civProfile && (civProfile.email || civProfile.phoneNumber || civProfile.phone))
    || localStorage.getItem('clearpath_civ_phone') || '';
  const cleanIdent = (rawIdent && String(rawIdent).trim() !== '.') ? String(rawIdent).trim() : 'Active Civilian';
  const phoneEl = document.getElementById('civUserPhoneDisplay');
  if (phoneEl) phoneEl.textContent = cleanIdent;
}

function updateCivStatus(text, online) {
  const chip = document.getElementById('civStatusChip');
  const dot  = chip?.querySelector('.status-dot');
  const txt  = document.getElementById('civStatusText');
  if (txt) txt.textContent = text;
  if (dot) {
    dot.style.background = online ? '#16a34a' : '#94a3b8';
  }
  if (chip) {
    chip.classList.remove('status-chip-duty');
    chip.classList.toggle('status-chip-live', online);
  }
}

async function tryRefreshCivilianToken() {
  const refreshToken = localStorage.getItem('clearpath_refresh_token');
  if (!refreshToken) return false;
  if (civRefreshingPromise) return civRefreshingPromise;

  civRefreshingPromise = (async () => {
    try {
      const res = await fetch('/api/auth/civilian/refresh', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ refreshToken })
      });
      if (!res.ok) return false;
      const data = await res.json();
      if (data && data.token) {
        civToken = data.token;
        localStorage.setItem('clearpath_token', data.token);
        if (data.refreshToken) {
          localStorage.setItem('clearpath_refresh_token', data.refreshToken);
        }
        return true;
      }
      return false;
    } catch (e) {
      return false;
    } finally {
      civRefreshingPromise = null;
    }
  })();

  return civRefreshingPromise;
}

/* ── WebSocket ──────────────────────────────────────────────── */
function connectCivilianWs() {
  if (!window.SockJS || !window.Stomp || !civToken) return;
  if (civWsConnecting) return;

  if (civWsReconnectTimer) {
    clearTimeout(civWsReconnectTimer);
    civWsReconnectTimer = null;
  }

  if (civStompClient) {
    try { civStompClient.disconnect(); } catch (e) {}
    civStompClient = null;
  }

  civWsConnecting = true;
  const sockUrl = window.location.origin + '/ws';
  const sock    = new SockJS(sockUrl);
  civStompClient = Stomp.over(sock);
  civStompClient.debug = () => {};

  civStompClient.connect(
    { Authorization: 'Bearer ' + civToken, token: civToken },
    () => {
      civWsConnecting = false;
      updateCivStatus('Live', true);
      // Subscribe to civilian-specific alert queue
      civStompClient.subscribe('/user/queue/alerts', onCivilianAlert);
      // Subscribe to global alerts topic for passed/cleared announcements
      civStompClient.subscribe('/topic/alerts/global', (frame) => {
        try {
          const payload = JSON.parse(frame.body);
          if (payload.type === 'ALERT_CLEARED' || payload.status === 'EXPIRED' || payload.status === 'PASSED') {
            dismissCivAlert();
          }
        } catch (e) { /* ignore */ }
      });
      // Immediately sync any active alert that fired while connecting
      pollCivilianActiveAlerts();
    },
    async () => {
      civWsConnecting = false;
      updateCivStatus('Reconnecting…', false);
      await tryRefreshCivilianToken();
      pollCivilianActiveAlerts();
      if (civToken && !civWsReconnectTimer) {
        civWsReconnectTimer = setTimeout(connectCivilianWs, 5000);
      }
    }
  );
}

function startCivilianAlertPolling() {
  if (civAlertPollInterval) clearInterval(civAlertPollInterval);
  pollCivilianActiveAlerts();
  civAlertPollInterval = setInterval(pollCivilianActiveAlerts, 4000);
}

async function pollCivilianActiveAlerts() {
  if (!civToken) return;
  try {
    let res = await fetch('/api/alerts/active', {
      headers: { 'Authorization': 'Bearer ' + civToken }
    });
    if (res.status === 401) {
      const refreshed = await tryRefreshCivilianToken();
      if (refreshed) {
        res = await fetch('/api/alerts/active', {
          headers: { 'Authorization': 'Bearer ' + civToken }
        });
      } else {
        showCivError('Session expired. Please sign in again.');
        civilianLogout();
        return;
      }
    }
    if (!res.ok) return;
    const alerts = await res.json();
    if (Array.isArray(alerts) && alerts.length > 0) {
      const topAlert = alerts[0];
      if (!civDismissedAlertId || topAlert.alertId !== civDismissedAlertId) {
        showCivAlert(topAlert);
      }
    } else {
      civDismissedAlertId = null;
      if (civActiveAlert) {
        dismissCivAlert(false);
      }
    }
  } catch (e) { /* ignore transient network error */ }
}

function onCivilianAlert(frame) {
  try {
    const payload = JSON.parse(frame.body);
    if (payload.type === 'AMBULANCE_APPROACHING' || payload.status === 'ACTIVE' || payload.status === 'APPROACHING') {
      showCivAlert(payload);
    } else if (payload.status === 'EXPIRED' || payload.status === 'PASSED' || payload.type === 'ALERT_CLEARED') {
      dismissCivAlert();
    }
  } catch (e) { /* ignore */ }
}

/* ── Alert display ──────────────────────────────────────────── */
function showCivAlert(payload) {
  const isSameAlert = civActiveAlert && civActiveAlert.alertId && payload.alertId && civActiveAlert.alertId === payload.alertId;
  civActiveAlert = payload;

  // Switch panels
  document.getElementById('civSafeState').style.display   = 'none';
  document.getElementById('civAlertState').style.display  = '';

  // Distance
  const metres = payload.distance != null ? payload.distance : Math.round((payload.distanceKm || 0) * 1000);
  document.getElementById('civDistanceNum').textContent =
    metres >= 1000 ? (metres / 1000).toFixed(1) + ' km' : metres + ' m';

  // "Move left and give way" prompt within short distance (<= 1 km / 1000 m)
  const giveWayPrompt = document.getElementById('civGiveWayPrompt');
  if (giveWayPrompt) {
    giveWayPrompt.style.display = metres <= 1000 ? 'block' : 'none';
  }

  // Direction (from, not to)
  const travelDir = payload.direction || payload.compassDirection;
  const fromDir = payload.approachingFrom || oppositeDirection(travelDir);
  document.getElementById('civAlertDirection').textContent = 'From ' + fromDir;
  document.getElementById('civAlertRoad').textContent = payload.roadName || '—';
  document.getElementById('civAlertStatus').textContent = 'Approaching';

  // Map
  const ambLat = payload.ambulanceLat != null ? payload.ambulanceLat : payload.latitude;
  const ambLon = payload.ambulanceLon != null ? payload.ambulanceLon : payload.longitude;
  if (ambLat != null && ambLon != null) {
    initCivAlertMap(ambLat, ambLon);
  }

  // Audio siren & continuous vibration (don't restart on 4s distance refresh of same alert)
  if (!isSameAlert) {
    if (window.ambulanceSiren) window.ambulanceSiren.start();
    else if (window.playSiren) window.playSiren();
    else if (navigator.vibrate) {
      try { navigator.vibrate([400, 200, 400, 200, 400]); } catch(e){}
    }
  }
}

function dismissCivAlert(userInitiated = false) {
  if (userInitiated && civActiveAlert && civActiveAlert.alertId) {
    civDismissedAlertId = civActiveAlert.alertId;
  }
  civActiveAlert = null;
  const alertState = document.getElementById('civAlertState');
  if (alertState) alertState.style.display = 'none';
  const safeState = document.getElementById('civSafeState');
  if (safeState) safeState.style.display = '';

  const giveWayPrompt = document.getElementById('civGiveWayPrompt');
  if (giveWayPrompt) giveWayPrompt.style.display = 'none';

  if (window.stopAmbulanceAlarm) window.stopAmbulanceAlarm();
  else if (window.ambulanceSiren) window.ambulanceSiren.stop();
  else if (window.stopSiren) window.stopSiren();

  if ('vibrate' in navigator) {
    try {
      navigator.vibrate(0);
      navigator.vibrate([]);
    } catch(e){}
  }
}

function initCivAlertMap(ambLat, ambLon) {
  const mapEl = document.getElementById('civAlertMap');
  if (!mapEl || !window.L) return;

  const centerLat = civMyLat || ambLat;
  const centerLon = civMyLon || ambLon;

  if (!civAlertMap) {
    civAlertMap = L.map('civAlertMap', { zoomControl: false, attributionControl: false });
    L.tileLayer('https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png').addTo(civAlertMap);
  }

  civAlertMap.setView([centerLat, centerLon], 15);

  // Ambulance marker (red)
  if (civAmbMarker) civAmbMarker.remove();
  const ambIcon = L.divIcon({
    html: '<div style="background:#C72020;width:16px;height:16px;border-radius:50%;border:3px solid #fff;box-shadow:0 0 8px rgba(199,32,32,.7);"></div>',
    iconAnchor: [8, 8], className: ''
  });
  civAmbMarker = L.marker([ambLat, ambLon], { icon: ambIcon })
    .bindPopup('Ambulance location').addTo(civAlertMap);

  // My position marker (blue)
  if (civMyLat && civMyLon) {
    if (civMeMarker) civMeMarker.remove();
    const meIcon = L.divIcon({
      html: '<div style="background:#1354C4;width:12px;height:12px;border-radius:50%;border:2px solid #fff;"></div>',
      iconAnchor: [6, 6], className: ''
    });
    civMeMarker = L.marker([civMyLat, civMyLon], { icon: meIcon })
      .bindPopup('Your location').addTo(civAlertMap);
  }
}

/* ── Location sharing ───────────────────────────────────────── */
function startCivilianLocation() {
  const locText = document.getElementById('civLocationText');
  const locDot = document.getElementById('civLocationDot');

  if (!navigator.geolocation) {
    if (locText) locText.textContent = 'Please allow location access to continue';
    if (locDot) locDot.style.background = '#ef4444';
    return;
  }

  const opts = { enableHighAccuracy: true, timeout: 15000, maximumAge: 5000 };

  const watchId = navigator.geolocation.watchPosition(
    pos => {
      civMyLat = pos.coords.latitude;
      civMyLon = pos.coords.longitude;
      if (locDot) locDot.style.background = '#16a34a';
      if (locText) {
        locText.textContent = 'Sharing — ' + civMyLat.toFixed(4) + ', ' + civMyLon.toFixed(4);
      }

      sendCivLocation(civMyLat, civMyLon, pos.coords.heading, pos.coords.speed);

      // Update map if alert active
      if (civActiveAlert && civAlertMap && civMeMarker) {
        civMeMarker.setLatLng([civMyLat, civMyLon]);
      }
    },
    err => {
      if (locDot) locDot.style.background = '#ef4444';
      if (locText) {
        locText.textContent = 'Please allow location access to continue';
      }
    },
    opts
  );

  // Send location every 5 seconds even without movement
  civLocInterval = setInterval(() => {
    if (civMyLat && civMyLon) {
      sendCivLocation(civMyLat, civMyLon, null, null);
    }
  }, 5000);

  // Store watchId for cleanup
  window._civWatchId = watchId;
}

async function sendCivLocation(lat, lon, heading, speed) {
  if (!civToken) return;
  const payload = { latitude: lat, longitude: lon, heading: heading || 0, speed: speed || 0 };
  try {
    let res = await fetch('/api/location/update', {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'Authorization': 'Bearer ' + civToken
      },
      body: JSON.stringify(payload)
    });
    if (res.status === 401) {
      const refreshed = await tryRefreshCivilianToken();
      if (refreshed) {
        res = await fetch('/api/location/update', {
          method: 'POST',
          headers: {
            'Content-Type': 'application/json',
            'Authorization': 'Bearer ' + civToken
          },
          body: JSON.stringify(payload)
        });
      }
    }
    if (!res.ok) {
      await fetch('/api/civilian/location', {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          'Authorization': 'Bearer ' + civToken
        },
        body: JSON.stringify(payload)
      });
    } else if (!civActiveAlert) {
      pollCivilianActiveAlerts();
    }
  } catch (e) { /* silent — will retry */ }
}

function stopCivilianLocation() {
  if (window._civWatchId != null) {
    navigator.geolocation.clearWatch(window._civWatchId);
    window._civWatchId = null;
  }
  if (civLocInterval) { clearInterval(civLocInterval); civLocInterval = null; }
  if (civAlertPollInterval) { clearInterval(civAlertPollInterval); civAlertPollInterval = null; }
  if (civWsReconnectTimer) { clearTimeout(civWsReconnectTimer); civWsReconnectTimer = null; }
  civWsConnecting = false;

  // Mark inactive on server
  if (civToken) {
    fetch('/api/civilian/location/stop', {
      method: 'DELETE',
      headers: { 'Authorization': 'Bearer ' + civToken }
    }).catch(() => {});
  }
}

/* ── Logout ─────────────────────────────────────────────────── */
function civilianLogout() {
  if (window.stopAmbulanceAlarm) window.stopAmbulanceAlarm();
  else if (window.ambulanceSiren) window.ambulanceSiren.stop();
  if ('vibrate' in navigator) {
    try { navigator.vibrate(0); navigator.vibrate([]); } catch(e){}
  }

  stopCivilianLocation();
  if (civStompClient) { try { civStompClient.disconnect(); } catch(e){} }
  localStorage.removeItem('clearpath_token');
  localStorage.removeItem('clearpath_role');
  localStorage.removeItem('clearpath_auth_provider');
  localStorage.removeItem('clearpath_refresh_token');
  localStorage.removeItem('clearpath_civ_profile');
  localStorage.removeItem('clearpath_civ_phone');
  civToken = civProfile = civStompClient = civActiveAlert = civDismissedAlertId = null;
  dismissCivAlert(false);
  showRoleChooser();
}

/* ──────────────────────────────────────────────────────────────
   HELPERS
─────────────────────────────────────────────────────────────── */
function oppositeDirection(dir) {
  const opp = { N:'South', S:'North', E:'West', W:'East',
                NE:'Southwest', SW:'Northeast', NW:'Southeast', SE:'Northwest' };
  return opp[dir] || dir || '—';
}

function showCivError(msg) {
  const el = document.getElementById('civLoginErrorMsg');
  if (!el) return;
  el.textContent = msg;
  el.hidden = false;
}
function hideCivError() {
  const el = document.getElementById('civLoginErrorMsg');
  if (el) el.hidden = true;
}

function setBtn(id, label, disabled) {
  const btn = document.getElementById(id);
  if (!btn) return;
  btn.textContent = label;
  btn.disabled = disabled;
}
