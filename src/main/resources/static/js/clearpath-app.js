/**
 * ClearPath — Emergency Traffic Clearance Client Application
 * All existing API endpoints, WebSocket topics, element IDs,
 * and functions preserved. UI behaviour enhanced.
 */

const AppState = {
  token: localStorage.getItem('clearpath_jwt') || (localStorage.getItem('clearpath_role') === 'POLICE' ? localStorage.getItem('clearpath_token') : null),
  officer: null,
  isOnDuty: false,
  coords: { lat: 13.0489, lon: 80.1084, heading: 0, speed: 0 },
  roadName: 'Poonamallee High Road',
  simulated: false,
  isManualLocation: false,
  locationLockedUntilLogout: localStorage.getItem('clearpath_loc_locked') === 'true',
  selectedCompass: 'N',
  map: null,
  officerMarker: null,
  ambulanceMarker: null,
  routeLine: null,
  routeHaloLine: null,
  corridorCone: null,
  civilianZoneCone: null,
  nearbyOfficerMarkers: [],
  statsInterval: null,
  stompClient: null,
  wsReconnectTimer: null,
  pingInterval: null,
  watchId: null,
  activeSenderAlertId: null,
  currentIncomingAlert: null,
  pickerMap: null,
  pickerMarker: null,
  tempPickerCoords: { lat: 13.0489, lon: 80.1084 }
};

// Preset locations for instant 2-device or multi-tab testing in Poonamallee, Chennai
const PRESETS = {
  origin: { lat: 13.0489, lon: 80.1084, label: 'Poonamallee Junction (Sender)' },
  ahead:  { lat: 13.0579, lon: 80.1084, label: '1 km North (Poonamallee High Rd)' },
  behind: { lat: 13.0399, lon: 80.1084, label: '1 km South (Trunk Rd — Filtered Out)' }
};

document.addEventListener('DOMContentLoaded', () => {
  initUIEvents();
  registerServiceWorker();

  // If civilian or ambulance driver is logged in, their module handles boot
  const role = localStorage.getItem('clearpath_role');
  if (role === 'CIVILIAN' || role === 'AMBULANCE') return;

  if (AppState.token) {
    fetchProfile();
  } else if (role === 'POLICE' || sessionStorage.getItem('clearpath_ui_screen') === 'loginScreen') {
    showScreen('loginScreen');
  }
  // Otherwise, civilian-app.js DOMContentLoaded shows the role chooser
});

function registerServiceWorker() {
  if ('serviceWorker' in navigator) {
    navigator.serviceWorker.register('/sw.js')
      .then(() => console.log('ClearPath Service Worker registered'))
      .catch(err => console.log('SW registration error:', err));
  }
}

function initUIEvents() {
  if (window._cpUiInitialized) return;
  window._cpUiInitialized = true;

  document.getElementById('loginBtn').addEventListener('click', handleLogin);
  document.getElementById('startDutyBtn').addEventListener('click', handleStartDuty);
  document.getElementById('endDutyBtn').addEventListener('click', handleEndDuty);
  document.getElementById('dutyLogoutBtn')?.addEventListener('click', handleLogout);
  document.getElementById('logoutBtn').addEventListener('click', handleLogout);
  document.getElementById('openTriggerModalBtn').addEventListener('click', openTriggerModal);
  document.getElementById('ackAlertBtn').addEventListener('click', handleAcknowledgeAlert);
  const handoffBtn = document.getElementById('handoffAlertBtn');
  if (handoffBtn) handoffBtn.addEventListener('click', handleHandoffAlert);
  document.getElementById('dismissAlertBtn').addEventListener('click', handleDismissAlert);
  document.getElementById('ambulancePassedBtn').addEventListener('click', handleAmbulancePassed);

  const quickStopBtn = document.getElementById('quickStopSirenBtn');
  if (quickStopBtn) quickStopBtn.addEventListener('click', handleQuickStopAlert);

  const dutyStopSirenBtn = document.getElementById('dutyStopSirenBtn');
  if (dutyStopSirenBtn) dutyStopSirenBtn.addEventListener('click', handleQuickStopAlert);

  const chooseLocBtn = document.getElementById('chooseLocationOnMapBtn');
  if (chooseLocBtn) chooseLocBtn.addEventListener('click', openManualLocationModal);

  const useGpsBtn = document.getElementById('useDeviceGpsBtn');
  if (useGpsBtn) useGpsBtn.addEventListener('click', resetToDeviceGps);

  const confirmManualLocBtn = document.getElementById('confirmManualLocationBtn');
  if (confirmManualLocBtn) confirmManualLocBtn.addEventListener('click', confirmManualLocation);

  const confirmLocBtn = document.getElementById('confirmLocationBtn');
  if (confirmLocBtn) confirmLocBtn.addEventListener('click', handleConfirmPoliceLocation);

  const searchBtn = document.getElementById('pickerSearchBtn');
  const searchInput = document.getElementById('pickerSearchInput');
  if (searchBtn) searchBtn.addEventListener('click', handlePickerPlaceSearch);
  if (searchInput) {
    searchInput.addEventListener('keydown', e => {
      if (e.key === 'Enter') {
        e.preventDefault();
        handlePickerPlaceSearch();
      }
    });
  }

  // Hold-to-confirm dispatch
  initHoldToConfirm();

  // Dev toggle
  const devBtn = document.getElementById('devToggleBtn');
  if (devBtn) {
    devBtn.addEventListener('click', () => {
      const selector = document.getElementById('devSelector');
      const expanded = devBtn.getAttribute('aria-expanded') === 'true';
      devBtn.setAttribute('aria-expanded', String(!expanded));
      if (expanded) {
        selector.hidden = true;
      } else {
        selector.hidden = false;
      }
    });
  }

  // Enter key on login inputs
  ['officerIdInput', 'passwordInput'].forEach(id => {
    const el = document.getElementById(id);
    if (el) el.addEventListener('keydown', e => { if (e.key === 'Enter') handleLogin(); });
  });
}

/* ── Hold-to-confirm ───────────────────────────────────────── */
let holdTimer = null;
let holdStart = null;
const HOLD_DURATION = 1600; // ms

function initHoldToConfirm() {
  const btn = document.getElementById('confirmTriggerBtn');
  const circle = document.getElementById('holdProgressCircle');
  const label  = document.getElementById('holdBtnLabel');
  if (!btn) return;

  const circumference = 113; // 2π × 18

  function startHold(e) {
    e.preventDefault();
    if (btn.classList.contains('dispatching')) return;
    btn.classList.add('holding');
    holdStart = Date.now();

    function tick() {
      const elapsed = Date.now() - holdStart;
      const progress = Math.min(elapsed / HOLD_DURATION, 1);
      const offset = circumference * (1 - progress);
      if (circle) circle.style.strokeDashoffset = offset;
      if (label) label.textContent = progress < 1 ? 'Hold to dispatch' : 'Dispatching...';

      if (progress < 1) {
        holdTimer = requestAnimationFrame(tick);
      } else {
        finishHold();
      }
    }
    holdTimer = requestAnimationFrame(tick);
  }

  function cancelHold() {
    if (holdTimer) cancelAnimationFrame(holdTimer);
    holdTimer = null;
    holdStart = null;
    btn.classList.remove('holding');
    if (circle) circle.style.strokeDashoffset = circumference;
    if (label) label.textContent = 'Hold to dispatch';
  }

  function finishHold() {
    btn.classList.remove('holding');
    btn.classList.add('dispatching');
    handleTriggerAlert().finally(() => {
      btn.classList.remove('dispatching');
      if (circle) circle.style.strokeDashoffset = circumference;
      if (label) label.textContent = 'Hold to dispatch';
    });
  }

  btn.addEventListener('mousedown', startHold);
  btn.addEventListener('touchstart', startHold, { passive: false });
  btn.addEventListener('mouseup', e => { if (holdStart && (Date.now() - holdStart) < HOLD_DURATION) cancelHold(); });
  btn.addEventListener('mouseleave', cancelHold);
  btn.addEventListener('touchend', e => { if (holdStart && (Date.now() - holdStart) < HOLD_DURATION) cancelHold(); });
  btn.addEventListener('touchcancel', cancelHold);
}

/* ── Screen management ─────────────────────────────────────── */
function showScreen(screenId) {
  // Hide all screens (police + civilian + driver)
  const allScreens = [
    'roleChooserScreen','loginScreen','homeScreen','dutyScreen',
    'civilianLoginScreen','civilianDashScreen',
    'driverLoginScreen','driverDashScreen'
  ];
  allScreens.forEach(id => {
    const el = document.getElementById(id);
    if (el) el.style.display = 'none';
  });

  const target = document.getElementById(screenId);
  if (target) target.style.display = '';
  if (screenId) {
    sessionStorage.setItem('clearpath_ui_screen', screenId);
  }

  if (screenId === 'dutyScreen' && AppState.map) {
    setTimeout(() => AppState.map.invalidateSize(), 200);
  }
}

function fillCredentials(id, label) {
  document.getElementById('officerIdInput').value = id;
  document.getElementById('passwordInput').value = 'password123';
  const errBox = document.getElementById('loginErrorMsg');
  errBox.textContent = `Profile selected: ${label}`;
  errBox.style.borderLeftColor = '#007AFF';
  errBox.style.background = '#EDF5FF';
  errBox.style.color = '#005EC4';
  errBox.hidden = false;
}

/* ── Auth ──────────────────────────────────────────────────── */
async function handleLogin() {
  const officerId = document.getElementById('officerIdInput').value.trim();
  const password  = document.getElementById('passwordInput').value;
  const errBox    = document.getElementById('loginErrorMsg');

  if (!officerId || !password) {
    showLoginError('Officer ID and password are required.');
    return;
  }

  const loginBtn = document.getElementById('loginBtn');
  loginBtn.textContent = 'Verifying...';
  loginBtn.disabled = true;

  try {
    const res = await fetch('/api/auth/login', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ officerId, password })
    });

    const data = await res.json();
    if (!res.ok) {
      showLoginError(data.message || 'Credentials not matched against police records. Try again.');
      return;
    }

    AppState.token = data.token;
    AppState.isManualLocation = false;
    AppState.simulated = false;
    AppState.locationLockedUntilLogout = false;
    localStorage.setItem('clearpath_jwt', data.token);
    localStorage.setItem('clearpath_token', data.token);
    localStorage.setItem('clearpath_role', 'POLICE');
    localStorage.removeItem('clearpath_loc_locked');
    errBox.hidden = true;
    await setOfficerProfile(data.profile);
  } catch (err) {
    showLoginError('Unable to connect to verification server. Check your connection.');
  } finally {
    loginBtn.textContent = 'Verify and enter';
    loginBtn.disabled = false;
  }
}

function showLoginError(msg) {
  const errBox = document.getElementById('loginErrorMsg');
  errBox.textContent = msg;
  errBox.style.borderLeftColor = '#FF3B30';
  errBox.style.background = '#FFF1F0';
  errBox.style.color = '#D70015';
  errBox.hidden = false;
}

async function fetchProfile() {
  try {
    const res = await fetch('/api/me', {
      headers: { 'Authorization': `Bearer ${AppState.token}` }
    });
    if (res.ok) {
      const profile = await res.json();
      setOfficerProfile(profile);
    } else {
      handleLogout();
    }
  } catch (e) {
    if (window.showRoleChooser) showRoleChooser();
    else showScreen('loginScreen');
  }
}

async function setOfficerProfile(profile) {
  AppState.officer = profile;
  AppState.isOnDuty = profile.onDuty;

  document.getElementById('profileName').textContent      = profile.name;
  document.getElementById('profileRank').textContent      = profile.rank;
  document.getElementById('profileBadge').textContent     = profile.badgeNumber;
  document.getElementById('profileOfficerId').textContent = profile.officerId;
  document.getElementById('profileStation').textContent   = `${profile.station} · ${profile.district}`;

  if (profile.photoUrl) {
    document.getElementById('profilePhoto').src = profile.photoUrl;
  } else {
    document.getElementById('profilePhoto').src = '/images/badge-avatar.svg';
  }

  if (AppState.isOnDuty) {
    AppState.locationLockedUntilLogout = true;
    localStorage.setItem('clearpath_loc_locked', 'true');
    try {
      const locRes = await fetch('/api/location/current', {
        headers: { 'Authorization': `Bearer ${AppState.token}` }
      });
      if (locRes.ok) {
        const locData = await locRes.json();
        if (typeof locData.latitude === 'number' && typeof locData.longitude === 'number') {
          AppState.coords.lat = locData.latitude;
          AppState.coords.lon = locData.longitude;
          AppState.isManualLocation = true;
        }
      }
    } catch (e) {}
  }

  updateHeaderStatus();
  updateLocationModeBadges();

  if (AppState.isOnDuty) {
    showScreen('dutyScreen');
    initMap();
    connectWebSocket();
    startLocationTracking();
    startCorridorStatsPolling();
    checkActiveAlerts();
  } else {
    showScreen('homeScreen');
  }
}

function updateHeaderStatus() {
  // Update both header status badges (home and duty screens each have one)
  document.querySelectorAll('#headerStatusBadge').forEach(badge => {
    const text = badge.querySelector('#headerStatusText') || badge;
    const textEl = badge.querySelector('[id="headerStatusText"]') || badge.lastElementChild;

    if (AppState.isOnDuty) {
      badge.classList.add('on-duty');
      if (textEl) textEl.textContent = 'On duty';
    } else if (AppState.officer) {
      badge.classList.remove('on-duty');
      if (textEl) textEl.textContent = 'Off duty';
    } else {
      badge.classList.remove('on-duty');
      if (textEl) textEl.textContent = 'Offline';
    }
  });
}

/* ── Location setup & manual picker ───────────────────────── */
function setPresetPosition(key) {
  const preset = PRESETS[key];
  if (preset) {
    setManualPoliceLocation(preset.lat, preset.lon, true);
  }
}

function updateLocationModeBadges() {
  const homeBadge = document.getElementById('homeLocModeBadge');
  const dutyBadge = document.getElementById('dutyLocModeBadge');
  const homeDisplay = document.getElementById('homeLocationDisplay');
  const homeGpsBtn = document.getElementById('useDeviceGpsBtn');
  const chooseLocBtn = document.getElementById('chooseLocationOnMapBtn');
  const landmarksPanel = document.getElementById('homeQuickLandmarksPanel');
  const lockedNotice = document.getElementById('homeLocationLockedNotice');

  const isLocked = AppState.locationLockedUntilLogout || AppState.isOnDuty;
  const isManual = AppState.isManualLocation || AppState.simulated;
  const modeText = isLocked ? 'Locked' : (isManual ? 'Manual Map' : 'Live GPS');
  const badgeClass = (isManual || isLocked) ? 'loc-mode-badge loc-mode-manual' : 'loc-mode-badge loc-mode-gps';

  if (homeBadge) {
    homeBadge.textContent = modeText;
    homeBadge.className = badgeClass;
  }
  if (dutyBadge) {
    dutyBadge.textContent = isManual ? 'Manual Map' : 'Live GPS';
    dutyBadge.className = badgeClass;
  }
  if (homeDisplay) {
    const roadPrefix = AppState.roadName ? `${AppState.roadName} · ` : '';
    homeDisplay.textContent = `${roadPrefix}${AppState.coords.lat.toFixed(4)}° N, ${AppState.coords.lon.toFixed(4)}° E ${isManual ? '(Manual Map)' : '(GPS)'}`;
  }
  if (chooseLocBtn) chooseLocBtn.style.display = isLocked ? 'none' : '';
  if (landmarksPanel) landmarksPanel.style.display = isLocked ? 'none' : '';
  if (lockedNotice) lockedNotice.style.display = isLocked ? 'block' : 'none';
  if (homeGpsBtn) homeGpsBtn.style.display = (!isLocked && isManual) ? 'inline-block' : 'none';

  const roadEl = document.getElementById('currentRoadName');
  if (roadEl) {
    roadEl.textContent = AppState.roadName
      ? `${AppState.roadName}${isLocked ? ' · Locked' : ''}`
      : (isManual ? 'Patrol post (Locked)' : 'Corridor monitoring active');
  }
}

function openManualLocationModal() {
  if (AppState.locationLockedUntilLogout || AppState.isOnDuty) {
    showToast('🔒 Location is locked for this session. Sign out to change it.');
    return;
  }
  const modal = document.getElementById('manualLocationModal');
  if (!modal) return;
  modal.style.display = 'flex';

  AppState.tempPickerCoords = {
    lat: AppState.coords.lat || 13.0489,
    lon: AppState.coords.lon || 80.1084
  };

  const resultsEl = document.getElementById('pickerSearchResults');
  if (resultsEl) { resultsEl.innerHTML = ''; resultsEl.style.display = 'none'; }

  updatePickerCoordsLabel(AppState.tempPickerCoords.lat, AppState.tempPickerCoords.lon);

  setTimeout(initPickerMap, 150);
}

function closeManualLocationModal() {
  const modal = document.getElementById('manualLocationModal');
  if (modal) modal.style.display = 'none';
}

function initPickerMap() {
  const container = document.getElementById('pickerMapContainer');
  if (!container || !window.L) return;

  const lat = AppState.tempPickerCoords.lat;
  const lon = AppState.tempPickerCoords.lon;

  if (!AppState.pickerMap) {
    AppState.pickerMap = L.map('pickerMapContainer', {
      zoomControl: true,
      attributionControl: false
    }).setView([lat, lon], 14);

    L.tileLayer('https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png', {
      maxZoom: 19
    }).addTo(AppState.pickerMap);

    const pinIcon = L.divIcon({
      className: 'picker-officer-pin',
      html: `<div style="background:#007AFF;color:#fff;border:3px solid #fff;border-radius:50%;width:32px;height:32px;display:flex;align-items:center;justify-content:center;box-shadow:0 4px 12px rgba(0,122,255,0.4);font-size:16px;">👮</div>`,
      iconSize: [32, 32],
      iconAnchor: [16, 16]
    });

    AppState.pickerMarker = L.marker([lat, lon], {
      icon: pinIcon,
      draggable: true
    }).addTo(AppState.pickerMap);

    AppState.pickerMarker.on('dragend', function(e) {
      const pos = e.target.getLatLng();
      AppState.tempPickerCoords.lat = pos.lat;
      AppState.tempPickerCoords.lon = pos.lng;
      updatePickerCoordsLabel(pos.lat, pos.lng);
    });

    AppState.pickerMap.on('click', function(e) {
      const pos = e.latlng;
      AppState.tempPickerCoords.lat = pos.lat;
      AppState.tempPickerCoords.lon = pos.lng;
      AppState.pickerMarker.setLatLng(pos);
      updatePickerCoordsLabel(pos.lat, pos.lng);
    });
  } else {
    AppState.pickerMap.invalidateSize();
    AppState.pickerMap.setView([lat, lon], 14);
    if (AppState.pickerMarker) {
      AppState.pickerMarker.setLatLng([lat, lon]);
    }
  }
}

let _pickerReverseTimer = null;
let _homeReverseTimer = null;
let _pinReverseTimer = null;

async function resolveRoadNameApi(lat, lon) {
  if (!AppState.token) return null;
  try {
    const res = await fetch(`/api/location/reverse?lat=${encodeURIComponent(lat)}&lon=${encodeURIComponent(lon)}`, {
      headers: { 'Authorization': `Bearer ${AppState.token}` }
    });
    if (!res.ok) return null;
    const data = await res.json();
    return data && data.roadName ? data.roadName : null;
  } catch (e) {
    return null;
  }
}

function updatePickerCoordsLabel(lat, lon, knownRoad = null) {
  const label = document.getElementById('pickerCoordsLabel');
  const roadEl = document.getElementById('pickerRoadLabel');
  if (label) {
    label.textContent = `${lat.toFixed(4)}° N, ${lon.toFixed(4)}° E`;
  }
  if (roadEl) {
    if (knownRoad) {
      roadEl.textContent = knownRoad;
      AppState.tempPickerRoad = knownRoad;
      return;
    }
    roadEl.textContent = 'Finding street name…';
    clearTimeout(_pickerReverseTimer);
    _pickerReverseTimer = setTimeout(async () => {
      const road = await resolveRoadNameApi(lat, lon);
      if (road && document.getElementById('pickerRoadLabel')) {
        document.getElementById('pickerRoadLabel').textContent = road;
        AppState.tempPickerRoad = road;
      }
    }, 240);
  }
}

async function handlePickerPlaceSearch() {
  const input = document.getElementById('pickerSearchInput');
  const resultsEl = document.getElementById('pickerSearchResults');
  if (!input || !resultsEl || !AppState.token) return;
  const q = input.value.trim();
  if (q.length < 2) {
    showToast('Type at least 2 letters to search a road or area.');
    return;
  }
  resultsEl.style.display = 'flex';
  resultsEl.innerHTML = '<div style="padding:8px 10px;font-size:0.8rem;color:var(--ink-2);">Searching…</div>';

  try {
    const res = await fetch(`/api/location/search?q=${encodeURIComponent(q)}`, {
      headers: { 'Authorization': `Bearer ${AppState.token}` }
    });
    const list = res.ok ? await res.json() : [];
    if (!Array.isArray(list) || list.length === 0) {
      resultsEl.innerHTML = '<div style="padding:8px 10px;font-size:0.8rem;color:var(--ink-2);">No matching road/area found. Try tapping on the map.</div>';
      return;
    }
    resultsEl.innerHTML = '';
    list.forEach(item => {
      const btn = document.createElement('button');
      btn.type = 'button';
      btn.className = 'picker-search-item';
      const title = document.createElement('strong');
      title.textContent = item.shortName || 'Selected location';
      const sub = document.createElement('span');
      sub.textContent = item.displayName || '';
      btn.appendChild(title);
      btn.appendChild(sub);
      btn.onclick = () => {
        resultsEl.style.display = 'none';
        setPickerPosition(item.latitude, item.longitude, item.shortName);
      };
      resultsEl.appendChild(btn);
    });
  } catch (e) {
    resultsEl.innerHTML = '<div style="padding:8px 10px;font-size:0.8rem;color:var(--red-dark);">Search unavailable right now.</div>';
  }
}

function setPickerPosition(lat, lon, labelText) {
  AppState.tempPickerCoords.lat = lat;
  AppState.tempPickerCoords.lon = lon;
  if (AppState.pickerMap && AppState.pickerMarker) {
    AppState.pickerMarker.setLatLng([lat, lon]);
    AppState.pickerMap.setView([lat, lon], 15);
  }
  updatePickerCoordsLabel(lat, lon, labelText || null);
  if (labelText) {
    showToast(`Selected: ${labelText}`);
  }
}

function centerPickerOnUserGps() {
  if ('geolocation' in navigator) {
    navigator.geolocation.getCurrentPosition(pos => {
      setPickerPosition(pos.coords.latitude, pos.coords.longitude, 'Device GPS');
    }, err => {
      showToast('GPS unavailable, using current position');
    }, { enableHighAccuracy: true });
  } else {
    showToast('Geolocation not supported');
  }
}

function confirmManualLocation() {
  if (AppState.tempPickerRoad) {
    AppState.roadName = AppState.tempPickerRoad;
  }
  setManualPoliceLocation(AppState.tempPickerCoords.lat, AppState.tempPickerCoords.lon, true);
  closeManualLocationModal();
}

function setManualPoliceLocation(lat, lon, announce = true) {
  if (AppState.locationLockedUntilLogout || AppState.isOnDuty) {
    showToast('🔒 Location is locked for this session. Sign out to change it.');
    return;
  }
  AppState.coords.lat = parseFloat(lat);
  AppState.coords.lon = parseFloat(lon);
  AppState.simulated = true;
  AppState.isManualLocation = true;

  updateCoordsDisplay();
  updateLocationModeBadges();

  clearTimeout(_homeReverseTimer);
  _homeReverseTimer = setTimeout(async () => {
    const road = await resolveRoadNameApi(AppState.coords.lat, AppState.coords.lon);
    if (road) {
      AppState.roadName = road;
      updateLocationModeBadges();
    }
  }, 150);

  if (AppState.map && AppState.officerMarker) {
    AppState.officerMarker.setLatLng([AppState.coords.lat, AppState.coords.lon]);
    AppState.map.setView([AppState.coords.lat, AppState.coords.lon], 16);
  }

  if (AppState.isOnDuty) {
    transmitLocation();
  }

  if (announce) {
    const label = AppState.roadName ? `${AppState.roadName} (${AppState.coords.lat.toFixed(4)}, ${AppState.coords.lon.toFixed(4)})` : `${AppState.coords.lat.toFixed(4)}, ${AppState.coords.lon.toFixed(4)}`;
    showToast(`📍 Police post set: ${label}`);
  }
}

function resetToDeviceGps() {
  if (AppState.locationLockedUntilLogout || AppState.isOnDuty) {
    showToast('🔒 Location is locked for this session. Sign out to change it.');
    return;
  }
  AppState.simulated = false;
  AppState.isManualLocation = false;
  updateLocationModeBadges();

  if ('geolocation' in navigator) {
    navigator.geolocation.getCurrentPosition(pos => {
      AppState.coords.lat = pos.coords.latitude;
      AppState.coords.lon = pos.coords.longitude;
      AppState.coords.heading = pos.coords.heading || 0;
      AppState.coords.speed = pos.coords.speed || 0;

      updateCoordsDisplay();
      updateLocationModeBadges();

      if (AppState.map && AppState.officerMarker) {
        AppState.officerMarker.setLatLng([AppState.coords.lat, AppState.coords.lon]);
        AppState.map.setView([AppState.coords.lat, AppState.coords.lon], 16);
      }
      if (AppState.isOnDuty) {
        transmitLocation();
      }
      showToast('📡 Switched back to Device GPS');
    }, err => {
      showToast('GPS unavailable, keeping current coordinates');
    }, { enableHighAccuracy: true });
  } else {
    showToast('GPS not supported');
  }
}

// Attach globally for inline HTML click handlers
window.openManualLocationModal = openManualLocationModal;
window.closeManualLocationModal = closeManualLocationModal;
window.setPickerPosition = setPickerPosition;
window.centerPickerOnUserGps = centerPickerOnUserGps;
window.confirmManualLocation = confirmManualLocation;
window.resetToDeviceGps = resetToDeviceGps;
window.setPresetPosition = setPresetPosition;
window.handleQuickStopAlert = handleQuickStopAlert;
window.startCenterPinMode = startCenterPinMode;
window.handleConfirmPoliceLocation = handleConfirmPoliceLocation;

/* ── Delivery-App Center Pin Mode & Duty Management ─────────── */
function startCenterPinMode() {
  if (AppState.locationLockedUntilLogout || AppState.isOnDuty) {
    showToast('🔒 Location is locked for this session. Sign out to change it.');
    return;
  }
  const pinOverlay = document.getElementById('centerPinOverlay');
  const confirmBar = document.getElementById('confirmLocationBar');
  const drawer = document.querySelector('.map-action-drawer');
  const floatBar = document.getElementById('dutyFloatingBar');

  if (pinOverlay) pinOverlay.style.display = 'flex';
  if (confirmBar) confirmBar.style.display = 'flex';
  if (drawer) drawer.style.display = 'none';
  if (floatBar) floatBar.style.display = 'none';

  if (AppState.officerMarker) {
    AppState.officerMarker.setOpacity(0);
  }

  if (AppState.map) {
    AppState.map.invalidateSize();
    const center = AppState.map.getCenter();
    updatePinCenterDisplay(center.lat, center.lng);

    AppState.map.off('move', onMapMoveForPin);
    AppState.map.on('move', onMapMoveForPin);
  }
}

function onMapMoveForPin() {
  if (!AppState.map) return;
  const center = AppState.map.getCenter();
  updatePinCenterDisplay(center.lat, center.lng);
}

function updatePinCenterDisplay(lat, lng) {
  const el = document.getElementById('pinCenterCoords');
  if (el) el.textContent = `Lat: ${lat.toFixed(4)}, Lon: ${lng.toFixed(4)}`;
  const roadEl = document.getElementById('pinCenterRoad');
  if (roadEl) {
    clearTimeout(_pinReverseTimer);
    _pinReverseTimer = setTimeout(async () => {
      const road = await resolveRoadNameApi(lat, lng);
      if (road && document.getElementById('pinCenterRoad')) {
        document.getElementById('pinCenterRoad').textContent = road;
        AppState.roadName = road;
      }
    }, 280);
  }
}

async function handleConfirmPoliceLocation() {
  if (!AppState.map) return;
  const confirmBtn = document.getElementById('confirmLocationBtn');
  if (confirmBtn) {
    confirmBtn.disabled = true;
    confirmBtn.textContent = 'Confirming...';
  }

  const center = AppState.locationLockedUntilLogout
    ? { lat: AppState.coords.lat, lng: AppState.coords.lon }
    : AppState.map.getCenter();
  const payload = {
    latitude: center.lat,
    longitude: center.lng,
    heading: AppState.coords.heading || 0,
    speed: AppState.coords.speed || 0
  };

  const controller = typeof AbortController !== 'undefined' ? new AbortController() : null;
  const abortTimer = controller ? setTimeout(() => controller.abort(), 25000) : null;

  try {
    const res = await fetch('/api/location/confirm', {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'Authorization': `Bearer ${AppState.token}`
      },
      body: JSON.stringify(payload),
      signal: controller ? controller.signal : undefined
    });

    if (!res.ok) {
      await fetch('/api/duty/start', {
        method: 'POST',
        headers: { 'Authorization': `Bearer ${AppState.token}` },
        signal: controller ? controller.signal : undefined
      });
    } else {
      try {
        const confirmData = await res.json();
        if (confirmData && confirmData.roadName) {
          AppState.roadName = confirmData.roadName;
        }
      } catch (e) {}
    }

    AppState.coords.lat = center.lat;
    AppState.coords.lon = center.lng;
    AppState.isManualLocation = true;
    AppState.isOnDuty = true;
    AppState.locationLockedUntilLogout = true;
    localStorage.setItem('clearpath_loc_locked', 'true');
    updateHeaderStatus();

    // Hide center pin overlay & confirm bar
    const pinOverlay = document.getElementById('centerPinOverlay');
    const confirmBar = document.getElementById('confirmLocationBar');
    const drawer = document.querySelector('.map-action-drawer');
    const floatBar = document.getElementById('dutyFloatingBar');

    if (pinOverlay) pinOverlay.style.display = 'none';
    if (confirmBar) confirmBar.style.display = 'none';
    if (drawer) drawer.style.display = '';
    if (floatBar) floatBar.style.display = '';

    if (AppState.map) {
      AppState.map.off('move', onMapMoveForPin);
    }

    if (AppState.officerMarker) {
      AppState.officerMarker.setLatLng([center.lat, center.lng]);
      AppState.officerMarker.setOpacity(1);
    }

    updateCoordsDisplay();
    updateLocationModeBadges();

    connectWebSocket();
    startLocationTracking();
    startCorridorStatsPolling();
    checkActiveAlerts();
    if (window.ClearPathWakeLock) window.ClearPathWakeLock.acquire('police');

    showToast('✓ Patrol location confirmed! Corridor monitoring active.');
  } catch (err) {
    console.error('Confirm location error:', err);
    showToast('Server is waking up or unreachable. Please try Confirm Location again.');
  } finally {
    if (abortTimer) clearTimeout(abortTimer);
    if (confirmBtn) {
      confirmBtn.disabled = false;
      confirmBtn.textContent = 'Confirm Location';
    }
  }
}

function getBrowserPositionFast() {
  const attempt = (options) => new Promise((resolve, reject) => {
    let settled = false;
    const hardTimer = setTimeout(() => {
      if (!settled) {
        settled = true;
        reject({ code: 3, message: 'Geolocation timeout' });
      }
    }, (options.timeout || 3500) + 500);

    navigator.geolocation.getCurrentPosition(
      (pos) => {
        if (!settled) {
          settled = true;
          clearTimeout(hardTimer);
          resolve(pos);
        }
      },
      (err) => {
        if (!settled) {
          settled = true;
          clearTimeout(hardTimer);
          reject(err);
        }
      },
      options
    );
  });

  // Try quick cached/high-accuracy first (3s), fall back to fast network/Wi-Fi location (3s)
  return attempt({ enableHighAccuracy: true, timeout: 3000, maximumAge: 60000 })
    .catch((err) => {
      if (err && err.code === 1) throw err; // Permission denied — do not retry
      return attempt({ enableHighAccuracy: false, timeout: 3000, maximumAge: 120000 });
    });
}

async function handleStartDuty() {
  if (AppState._startingDuty) return;
  AppState._startingDuty = true;

  const startBtn = document.getElementById('startDutyBtn');
  if (startBtn) {
    startBtn.textContent = 'Starting...';
    startBtn.disabled = true;
  }

  const notice = document.getElementById('permissionDeniedNotice');
  if (notice) notice.hidden = true;

  try {
    // If location was already locked during this login session, resume duty at the locked coordinates without moving pin
    if (AppState.locationLockedUntilLogout) {
      showScreen('dutyScreen');
      initMap();
      if (AppState.map) {
        AppState.map.invalidateSize();
        AppState.map.setView([AppState.coords.lat, AppState.coords.lon], 16);
      }
      await handleConfirmPoliceLocation();
      return;
    }

    if (!AppState.isManualLocation && !AppState.simulated) {
      if (!navigator.geolocation) {
        if (notice) {
          notice.textContent = 'Please allow location access to continue';
          notice.hidden = false;
        }
        return;
      }

      try {
        const pos = await getBrowserPositionFast();
        AppState.coords.lat     = pos.coords.latitude;
        AppState.coords.lon     = pos.coords.longitude;
        AppState.coords.heading = pos.coords.heading || 0;
        AppState.coords.speed   = pos.coords.speed   || 0;
      } catch (locErr) {
        console.warn('Geolocation notice:', locErr);
        if (locErr && locErr.code === 1) {
          if (notice) {
            notice.textContent = 'Please allow location access to continue';
            notice.hidden = false;
          }
          return; // Stop only when permission is actually denied
        }
        // GPS timeout / desktop without GPS hardware: continue to map center-pin using current/default coords
        showToast('GPS signal slow — move map to your spot and tap Confirm Location');
      }
    }

    showScreen('dutyScreen');
    initMap();
    if (AppState.map) {
      AppState.map.invalidateSize();
      AppState.map.setView([AppState.coords.lat, AppState.coords.lon], 16);
    }
    startCenterPinMode();
  } catch (err) {
    console.error('Start duty error:', err);
    showToast('Unable to open patrol map. Please refresh and try again.');
  } finally {
    AppState._startingDuty = false;
    if (startBtn) {
      startBtn.textContent = 'Start duty';
      startBtn.disabled = false;
    }
  }
}

function disconnectWebSocketSafely() {
  if (AppState.wsReconnectTimer) {
    clearTimeout(AppState.wsReconnectTimer);
    AppState.wsReconnectTimer = null;
  }
  if (AppState.stompClient) {
    try {
      AppState.stompClient.disconnect();
    } catch (e) {}
    AppState.stompClient = null;
  }
}

function stopLocationWatchSafely() {
  if (AppState.pingInterval) {
    clearInterval(AppState.pingInterval);
    AppState.pingInterval = null;
  }
  if (AppState.statsInterval) {
    clearInterval(AppState.statsInterval);
    AppState.statsInterval = null;
  }
  if (AppState.watchId != null && navigator.geolocation) {
    try {
      navigator.geolocation.clearWatch(AppState.watchId);
    } catch (e) {}
    AppState.watchId = null;
  }
}

async function handleEndDuty() {
  const confirmed = await showCustomConfirm({
    title: 'End Duty Shift?',
    message: 'Stop live GPS location sharing and end your current traffic duty shift?',
    confirmText: 'End Duty',
    cancelText: 'Stay on Duty',
    tone: 'danger'
  });
  if (!confirmed) return;

  stopAlarmImmediately();
  AppState.isOnDuty = false;
  AppState.currentIncomingAlert = null;
  stopLocationWatchSafely();
  disconnectWebSocketSafely();
  clearNearbyOfficerMarkers();
  clearOfficerRouteLine();
  clearCorridorCone();
  if (window.ClearPathWakeLock) window.ClearPathWakeLock.release('police');

  try {
    await fetch('/api/duty/end', {
      method: 'POST',
      headers: { 'Authorization': `Bearer ${AppState.token}` }
    });
  } catch (e) {}

  updateHeaderStatus();
  updateLocationModeBadges();
  showScreen('homeScreen');
}

async function handleLogout() {
  if (typeof showCustomConfirm === 'function') {
    const ok = await showCustomConfirm({
      title: 'Log out?',
      message: 'Are you sure you want to log out?',
      confirmText: 'Log out',
      cancelText: 'Cancel',
      tone: 'danger'
    });
    if (!ok) return;
  } else if (!window.confirm('Are you sure you want to log out?')) {
    return;
  }

  stopAlarmImmediately();

  const oldToken = AppState.token;
  if (oldToken && AppState.isOnDuty) {
    fetch('/api/duty/end', {
      method: 'POST',
      keepalive: true,
      headers: { 'Authorization': `Bearer ${oldToken}` }
    }).catch(() => {});
  }

  localStorage.removeItem('clearpath_jwt');
  localStorage.removeItem('clearpath_token');
  localStorage.removeItem('clearpath_role');
  localStorage.removeItem('clearpath_loc_locked');
  sessionStorage.removeItem('clearpath_ui_screen');
  AppState.token    = null;
  AppState.officer  = null;
  AppState.isOnDuty = false;
  AppState.isManualLocation = false;
  AppState.simulated = false;
  AppState.locationLockedUntilLogout = false;
  AppState.currentIncomingAlert = null;
  if (AppState.map) {
    try { AppState.map.remove(); } catch (e) {}
    AppState.map = null;
    AppState.officerMarker = null;
    AppState.ambulanceMarker = null;
    AppState.routeLine = null;
    AppState.routeHaloLine = null;
    AppState.corridorCone = null;
    AppState.civilianZoneCone = null;
    AppState.nearbyOfficerMarkers = [];
  }
  stopLocationWatchSafely();
  disconnectWebSocketSafely();
  clearNearbyOfficerMarkers();
  clearOfficerRouteLine();
  clearCorridorCone();
  if (window.ClearPathWakeLock) window.ClearPathWakeLock.release('police');
  updateHeaderStatus();
  updateLocationModeBadges();
  if (window.showRoleChooser) showRoleChooser();
  else showScreen('loginScreen');
}

/* ── Map ───────────────────────────────────────────────────── */
function initMap() {
  if (!window.L) {
    showToast('Map library is still loading. Check internet connection and retry.');
    return;
  }
  if (AppState.map) {
    AppState.map.invalidateSize();
    if (AppState.officerMarker) {
      AppState.officerMarker.setLatLng([AppState.coords.lat, AppState.coords.lon]);
    }
    AppState.map.setView([AppState.coords.lat, AppState.coords.lon], 16);
    return;
  }

  const mapContainer = document.getElementById('leafletMap');
  AppState.map = L.map(mapContainer, {
    zoomControl: false,
    attributionControl: false
  }).setView([AppState.coords.lat, AppState.coords.lon], 16);

  L.control.zoom({ position: 'bottomright' }).addTo(AppState.map);

  // Light tile layer to match the UI theme
  L.tileLayer('https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png', {
    maxZoom: 19
  }).addTo(AppState.map);

  const officerIcon = L.divIcon({
    className: 'officer-map-pin',
    html: `<div style="background:#007AFF;color:#fff;border:2.5px solid #fff;width:28px;height:28px;border-radius:50%;box-shadow:0 3px 10px rgba(0,122,255,0.45);display:flex;align-items:center;justify-content:center;font-size:14px;font-weight:bold;">👮</div>`,
    iconSize: [26, 26],
    iconAnchor: [13, 13]
  });

  const officerName = AppState.officer ? `${AppState.officer.rank} ${AppState.officer.name}` : 'Police Officer';
  AppState.officerMarker = L.marker([AppState.coords.lat, AppState.coords.lon], {
    icon: officerIcon,
    draggable: false
  }).addTo(AppState.map)
    .bindPopup(`<b>${officerName}</b><br><small style="color:#007AFF;font-weight:600;">🔒 Patrol post locked (Sign out to change location)</small>`);

  updateCoordsDisplay();
  updateLocationModeBadges();
}

function updateCoordsDisplay() {
  const el = document.getElementById('currentCoords');
  if (el) el.textContent = `Lat: ${AppState.coords.lat.toFixed(4)}, Lon: ${AppState.coords.lon.toFixed(4)}`;
}

function startLocationTracking() {
  transmitLocation();

  if (!AppState.pingInterval) {
    AppState.pingInterval = setInterval(transmitLocation, 6000);
  }

  if (!AppState.simulated && 'geolocation' in navigator) {
    if (AppState.watchId != null) {
      try { navigator.geolocation.clearWatch(AppState.watchId); } catch (e) {}
    }
    AppState.watchId = navigator.geolocation.watchPosition(pos => {
      if (!AppState.simulated && !AppState.isManualLocation) {
        AppState.coords.lat     = pos.coords.latitude;
        AppState.coords.lon     = pos.coords.longitude;
        AppState.coords.heading = pos.coords.heading || 0;
        AppState.coords.speed   = pos.coords.speed   || 0;
        if (AppState.officerMarker) {
          AppState.officerMarker.setLatLng([AppState.coords.lat, AppState.coords.lon]);
        }
        updateCoordsDisplay();
      }
    }, err => console.log('WatchPosition notice:', err.message), {
      enableHighAccuracy: true,
      maximumAge: 5000
    });
  }
}

async function transmitLocation() {
  if (!AppState.isOnDuty || !AppState.token) return;
  try {
    const res = await fetch('/api/location', {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'Authorization': `Bearer ${AppState.token}`
      },
      body: JSON.stringify({
        latitude:  AppState.coords.lat,
        longitude: AppState.coords.lon,
        heading:   AppState.coords.heading,
        speed:     AppState.coords.speed
      })
    });
    if (res.ok) {
      const el = document.getElementById('currentRoadName');
      if (el) {
        const roadLabel = AppState.roadName || ((AppState.isManualLocation || AppState.simulated) ? 'Patrol post' : 'Live GPS post');
        el.textContent = (AppState.isManualLocation || AppState.simulated) ? `${roadLabel} · Locked` : `${roadLabel} · GPS`;
      }
    }
  } catch (e) {
    console.debug('Telemetry ping skipped:', e);
  }
}

/* ── WebSocket ─────────────────────────────────────────────── */
function connectWebSocket() {
  if (!AppState.token || !AppState.isOnDuty) return;
  if (AppState.stompClient && AppState.stompClient.connected) return;

  if (AppState.wsReconnectTimer) {
    clearTimeout(AppState.wsReconnectTimer);
    AppState.wsReconnectTimer = null;
  }

  const socket = new SockJS('/ws');
  AppState.stompClient = Stomp.over(socket);
  AppState.stompClient.debug = null;

  AppState.stompClient.connect({
    'Authorization': `Bearer ${AppState.token}`,
    'token': AppState.token
  }, frame => {
    console.log('Connected to ClearPath STOMP Dispatch');

    AppState.stompClient.subscribe('/user/queue/alerts', message => {
      try {
        const alertData = JSON.parse(message.body);
        handleIncomingEmergencyAlert(alertData);
      } catch (e) {
        console.error('Failed to process incoming alert:', e);
      }
    });

    AppState.stompClient.subscribe('/topic/alerts/global', message => {
      try {
        const data = JSON.parse(message.body);
        if (data.type === 'ALERT_CLEARED' || data.status === 'PASSED' || data.status === 'EXPIRED') {
          if (!AppState.currentIncomingAlert || !data.alertId || AppState.currentIncomingAlert.alertId === data.alertId) {
            AppState.currentIncomingAlert = null;
            stopAlarmImmediately();
            showToast(data.message || 'Ambulance has passed. Alert cleared.');
          }
        }
      } catch (e) {}
    });

    AppState.stompClient.subscribe('/topic/junctions/all', message => {
      try {
        const j = JSON.parse(message.body);
        if (j && j.junctionCode) {
          AppState._policeJunctions = AppState._policeJunctions || {};
          AppState._policeJunctions[j.junctionCode] = j;
          renderPoliceJunctionMarkers();
        }
      } catch (e) {}
    });

    loadPoliceJunctionMarkers();

    if (AppState.activeSenderAlertId) {
      subscribeToAlertUpdates(AppState.activeSenderAlertId);
    }
  }, error => {
    console.warn('STOMP reconnecting in 5s...', error);
    if (AppState.token && AppState.isOnDuty) {
      AppState.wsReconnectTimer = setTimeout(connectWebSocket, 5000);
    }
  });
}

function subscribeToAlertUpdates(alertId) {
  if (!AppState.stompClient || !AppState.stompClient.connected) return;

  AppState.stompClient.subscribe(`/topic/alerts/${alertId}`, message => {
    const data = JSON.parse(message.body);
    if (data.status === 'PASSED' || data.status === 'EXPIRED') {
      document.getElementById('senderActiveStatus').style.display = 'none';
      AppState.activeSenderAlertId = null;
      if (AppState.ambulanceMarker) {
        AppState.map.removeLayer(AppState.ambulanceMarker);
        AppState.ambulanceMarker = null;
      }
      clearOfficerRouteLine();
      clearCorridorCone();
      showToast('Ambulance alert cleared. Traffic flow normal.');
    } else if (data.type === 'AMBULANCE_MOVED') {
      const roadEl = document.getElementById('senderRoadLabel');
      const ackEl  = document.getElementById('senderAckCounter');
      if (roadEl && data.roadName) roadEl.textContent = `${data.roadName} (facing ${data.compassDirection || 'N'})`;
      if (ackEl && data.notifiedCount != null) ackEl.textContent = `${data.acknowledgedCount || 0} / ${data.notifiedCount} acked`;
      if (AppState.ambulanceMarker && data.latitude != null && data.longitude != null) {
        AppState.ambulanceMarker.setLatLng([data.latitude, data.longitude]);
      }
      if (Array.isArray(data.routeCoords)) {
        drawOfficerRouteLine(data.routeCoords);
      }
      if (data.latitude != null && data.longitude != null) {
        const deg = { N:0, NE:45, E:90, SE:135, S:180, SW:225, W:270, NW:315 }[data.compassDirection] || 0;
        drawCorridorCone(data.latitude, data.longitude, deg);
      }
      if (data.updatedByOfficer) {
        showToast(`🚑 Ambulance moved to ${data.roadName || 'next post'} (${data.updatedByOfficer})`);
      }
    } else {
      const el = document.getElementById('senderAckCounter');
      if (el) el.textContent = `${data.acknowledgedCount} / ${data.notifiedCount} acked`;
    }
  });
}

/* ── Trigger modal ─────────────────────────────────────────── */
function openTriggerModal() {
  document.getElementById('triggerModal').className = 'modal-overlay active';
}

function closeTriggerModal() {
  document.getElementById('triggerModal').className = 'modal-overlay';
}

function selectCompass(dir) {
  AppState.selectedCompass = dir;
  document.querySelectorAll('.compass-btn').forEach(btn => {
    btn.classList.toggle('selected', btn.getAttribute('data-dir') === dir);
  });

  // Rotate needle indicator if present
  const needle = document.getElementById('compassNeedle');
  if (needle) {
    const deg = {N:0,NE:45,E:90,SE:135,S:180,SW:225,W:270,NW:315}[dir] || 0;
    needle.style.transform = `rotate(${deg}deg)`;
  }
}

async function handleTriggerAlert() {
  const confirmBtn = document.getElementById('confirmTriggerBtn');
  const type  = document.getElementById('ambulanceTypeSelect').value;
  const plate = document.getElementById('ambulancePlateInput').value.trim();

  try {
    const res = await fetch('/api/alerts', {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'Authorization': `Bearer ${AppState.token}`
      },
      body: JSON.stringify({
        latitude:         AppState.coords.lat,
        longitude:        AppState.coords.lon,
        compassDirection: AppState.selectedCompass,
        ambulanceType:    type,
        ambulancePlate:   plate
      })
    });

    const data = await res.json();
    if (!res.ok) {
      await showCustomAlert({
        title: 'Unable to Dispatch',
        message: data.message || 'Trigger rejected.',
        tone: 'danger'
      });
      return;
    }

    closeTriggerModal();
    AppState.activeSenderAlertId = data.alertId;

    // Show sender status bar
    const roadEl = document.getElementById('senderRoadLabel');
    const ackEl  = document.getElementById('senderAckCounter');
    const roadsEl = document.getElementById('senderConnectingRoads');
    if (roadEl)  roadEl.textContent  = `${data.roadName || 'Main Corridor'} (facing ${data.compassDirection})`;
    if (ackEl)   ackEl.textContent   = `0 / ${data.notifiedCount} acked`;
    if (roadsEl) roadsEl.textContent = data.connectingRoads && data.connectingRoads.length > 0
      ? data.connectingRoads.join(', ') : 'Arterial junctions';
    document.getElementById('senderActiveStatus').style.display = 'block';

    subscribeToAlertUpdates(data.alertId);

    const officerCount = data.notifiedCount || 0;
    const civCount = data.civilianNotifiedCount || 0;
    const summaryText = `${officerCount} officer${officerCount === 1 ? '' : 's'} & ${civCount} civilian${civCount === 1 ? '' : 's'} alerted`;

    // Plot ambulance on map
    if (AppState.map) {
      if (AppState.ambulanceMarker) AppState.map.removeLayer(AppState.ambulanceMarker);
      const ambIcon = L.divIcon({
        className: 'amb-map-pin',
        html: `<div style="background:#FF3B30;border:2.5px solid #fff;width:26px;height:26px;border-radius:8px;display:flex;align-items:center;justify-content:center;color:#fff;font-weight:800;font-size:12px;box-shadow:0 3px 10px rgba(255,59,48,0.5);">A</div>`,
        iconSize: [24, 24],
        iconAnchor: [12, 12]
      });
      AppState.ambulanceMarker = L.marker([AppState.coords.lat, AppState.coords.lon], { icon: ambIcon })
        .addTo(AppState.map)
        .bindPopup(`<b>Ambulance dispatched (${data.compassDirection})</b><br>${summaryText}`)
        .openPopup();
      if (Array.isArray(data.routeCoords)) {
        drawOfficerRouteLine(data.routeCoords);
      }
      drawCorridorCone(
        AppState.coords.lat,
        AppState.coords.lon,
        data.headingDeg != null ? data.headingDeg : 0
      );
    }

    // Count-up animation for notified count
    animateCountUp(officerCount);

    await showCustomAlert({
      title: 'Alert Dispatched',
      message: `${summaryText} within 5 km ahead.`,
      tone: 'success'
    });
  } catch (err) {
    await showCustomAlert({
      title: 'Connection Error',
      message: 'Failed to trigger alert. Check your internet connection.',
      tone: 'danger'
    });
  }
}

function animateCountUp(target) {
  const el = document.getElementById('senderAckCounter');
  if (!el) return;
  let current = 0;
  const step = Math.max(1, Math.floor(target / 20));
  const timer = setInterval(() => {
    current = Math.min(current + step, target);
    el.textContent = `0 / ${current} acked`;
    if (current >= target) clearInterval(timer);
  }, 40);
}

/* ── Incoming alert & Alarm Controls ────────────────────────── */
function stopAlarmImmediately() {
  if (AppState._incomingExpireTimer) {
    clearTimeout(AppState._incomingExpireTimer);
    AppState._incomingExpireTimer = null;
  }
  if (window.stopAmbulanceAlarm) {
    window.stopAmbulanceAlarm();
  } else if (window.ambulanceSiren) {
    window.ambulanceSiren.stop();
  }
  if ('vibrate' in navigator) {
    try {
      navigator.vibrate(0);
      navigator.vibrate([]);
    } catch (e) {}
  }
  const overlay = document.getElementById('sirenAlertOverlay');
  if (overlay) {
    overlay.className = 'siren-alert-container';
    overlay.style.display = '';
  }
  const dutyStopBtn = document.getElementById('dutyStopSirenBtn');
  if (dutyStopBtn) {
    dutyStopBtn.style.display = 'none';
  }
}

function handleQuickStopAlert() {
  stopAlarmImmediately();
  showToast('🛑 Alarm and vibration stopped.');
}

function handleIncomingEmergencyAlert(alert) {
  if (alert && alert.expiresAt && Date.parse(alert.expiresAt) <= Date.now()) {
    return;
  }
  AppState.currentIncomingAlert = alert;

  if (AppState._incomingExpireTimer) {
    clearTimeout(AppState._incomingExpireTimer);
  }
  let remainingMs = 60000;
  if (alert && alert.expiresAt) {
    const parsedExp = Date.parse(alert.expiresAt);
    if (!Number.isNaN(parsedExp)) {
      remainingMs = Math.max(500, Math.min(60000, parsedExp - Date.now()));
    }
  }
  AppState._incomingExpireTimer = setTimeout(() => {
    AppState.currentIncomingAlert = null;
    stopAlarmImmediately();
  }, remainingMs);

  // Show the full-screen receiver overlay immediately (override any inline display:none)
  const overlay = document.getElementById('sirenAlertOverlay');
  if (overlay) {
    overlay.style.display = 'flex';
    overlay.className = 'siren-alert-container active';
    overlay.scrollTop = 0;
  }

  // Also show the backup Off / Stop Siren button on the duty screen
  const dutyStopBtn = document.getElementById('dutyStopSirenBtn');
  if (dutyStopBtn) {
    dutyStopBtn.style.display = 'flex';
  }

  try {
    const senderEl  = document.getElementById('alertSenderName');
    const badgeEl   = document.getElementById('alertSenderBadge');
    const roadEl    = document.getElementById('alertRoadName');
    const distEl    = document.getElementById('alertDistanceVal');
    const headingEl = document.getElementById('alertHeadingVal');

    const senderRank = (alert.sender && alert.sender.rank) ? alert.sender.rank : 'Traffic Officer';
    const senderName = (alert.sender && alert.sender.name) ? alert.sender.name : (alert.reportingOfficerName || 'Dispatch');
    const badgeNum   = (alert.sender && alert.sender.badgeNumber) ? alert.sender.badgeNumber : (alert.reportingOfficerId || 'POLICE');
    const station    = (alert.sender && alert.sender.station) ? alert.sender.station : 'Traffic Division';
    const distKm     = typeof alert.distanceKm === 'number' ? alert.distanceKm : 0;
    const headingDeg = typeof alert.headingDeg === 'number' ? alert.headingDeg : 0;

    if (senderEl)  senderEl.textContent  = `${senderRank} ${senderName}`;
    if (badgeEl)   badgeEl.textContent   = `${badgeNum} — ${station}`;
    if (roadEl)    roadEl.textContent    = alert.roadName || 'Main Road Corridor';
    if (distEl)    distEl.textContent    = `${distKm.toFixed(2)} km`;
    if (headingEl) headingEl.textContent = `Facing ${alert.compassDirection || 'N'} (${headingDeg.toFixed(0)}°)`;

    const roadList = document.getElementById('alertConnectingRoadsList');
    if (roadList) {
      roadList.innerHTML = '';
      if (alert.connectingRoads && alert.connectingRoads.length > 0) {
        alert.connectingRoads.forEach(r => {
          const span = document.createElement('span');
          span.className = 'connecting-road-badge';
          span.textContent = r;
          roadList.appendChild(span);
        });
      } else {
        roadList.innerHTML = '<span class="connecting-road-badge">Forward junctions</span>';
      }
    }

    // Animate the distance number counting down
    animateDistanceCountIn(distKm);

    const isTripAlert = Boolean(alert && (alert.source === 'TRIP' || Number(alert.alertId) < 0));
    const ackBtn = document.getElementById('ackAlertBtn');
    const handoffBtn = document.getElementById('handoffAlertBtn');
    if (ackBtn) ackBtn.style.display = isTripAlert ? 'none' : '';
    if (handoffBtn) handoffBtn.style.display = isTripAlert ? 'none' : '';
  } catch (domErr) {
    console.error('Error populating incoming alert UI:', domErr);
  }

  // Start siren, spoken guidance & vibration
  if (window.ambulanceSiren) {
    window.ambulanceSiren.start();
  }
  if (window.speakPoliceAmbulanceAlert) {
    window.speakPoliceAmbulanceAlert(alert.roadName, alert.distanceKm || 0, alert.compassDirection);
  }
  if ('vibrate' in navigator) {
    try {
      navigator.vibrate([300, 100, 300, 100, 500]);
    } catch (e) {}
  }
}

function animateDistanceCountIn(targetKm) {
  const el = document.getElementById('alertDistanceVal');
  if (!el) return;
  let start = targetKm * 1.15;
  const startTime = Date.now();
  const duration = 1200;
  function tick() {
    const t = Math.min((Date.now() - startTime) / duration, 1);
    const ease = 1 - Math.pow(1 - t, 3);
    const val = start + (targetKm - start) * ease;
    el.textContent = `${val.toFixed(2)} km`;
    if (t < 1) requestAnimationFrame(tick);
  }
  requestAnimationFrame(tick);
}

async function handleAcknowledgeAlert() {
  const alertId = AppState.currentIncomingAlert ? AppState.currentIncomingAlert.alertId : null;
  stopAlarmImmediately();

  if (!alertId) return;

  try {
    await fetch(`/api/alerts/${alertId}/ack`, {
      method: 'POST',
      headers: { 'Authorization': `Bearer ${AppState.token}` }
    });
    showToast('✓ Acknowledged. Route clearance confirmed.');
  } catch (e) {
    console.error('Ack error:', e);
  }
}

async function handleHandoffAlert() {
  const alertId = AppState.currentIncomingAlert ? AppState.currentIncomingAlert.alertId : null;
  stopAlarmImmediately();
  if (!alertId) return;

  try {
    const res = await fetch(`/api/alerts/${alertId}/handoff`, {
      method: 'POST',
      headers: { 'Authorization': `Bearer ${AppState.token}` }
    });
    if (res.ok) {
      const updated = await res.json();
      if (AppState.map && Array.isArray(updated.routeCoords)) {
        drawOfficerRouteLine(updated.routeCoords);
      }
      if (AppState.map && updated.latitude != null && updated.longitude != null) {
        drawCorridorCone(updated.latitude, updated.longitude, updated.headingDeg || 0);
      }
      showToast('🚑 Ambulance spot updated! Drivers ahead notified.');
    } else {
      showToast('Unable to update ambulance position.');
    }
  } catch (e) {
    console.error('Handoff error:', e);
  }
}

function clearOfficerRouteLine() {
  if (!AppState.map) return;
  if (AppState.routeLine) {
    AppState.map.removeLayer(AppState.routeLine);
    AppState.routeLine = null;
  }
  if (AppState.routeHaloLine) {
    AppState.map.removeLayer(AppState.routeHaloLine);
    AppState.routeHaloLine = null;
  }
}

function drawOfficerRouteLine(routeCoords) {
  if (!AppState.map || !window.L || !Array.isArray(routeCoords) || routeCoords.length < 2) return;
  clearOfficerRouteLine();
  AppState.routeHaloLine = L.polyline(routeCoords, {
    color: '#007AFF',
    weight: 9,
    opacity: 0.25,
    lineCap: 'round',
    lineJoin: 'round'
  }).addTo(AppState.map);
  AppState.routeLine = L.polyline(routeCoords, {
    color: '#FF3B30',
    weight: 4.5,
    opacity: 0.92,
    lineCap: 'round',
    lineJoin: 'round'
  }).addTo(AppState.map);
}

function projectConePoint(latDeg, lonDeg, bearingDeg, distanceKm) {
  const R = 6371.0088;
  const ang = distanceKm / R;
  const lat1 = (latDeg * Math.PI) / 180;
  const lon1 = (lonDeg * Math.PI) / 180;
  const brng = (bearingDeg * Math.PI) / 180;
  const lat2 = Math.asin(Math.sin(lat1) * Math.cos(ang) + Math.cos(lat1) * Math.sin(ang) * Math.cos(brng));
  const lon2 = lon1 + Math.atan2(Math.sin(brng) * Math.sin(ang) * Math.cos(lat1), Math.cos(ang) - Math.sin(lat1) * Math.sin(lat2));
  return [(lat2 * 180) / Math.PI, (lon2 * 180) / Math.PI];
}

function buildSectorPoints(lat, lon, headingDeg, radiusKm) {
  const pts = [[lat, lon]];
  const startDeg = headingDeg - 60;
  const endDeg = headingDeg + 60;
  const steps = 24;
  for (let i = 0; i <= steps; i++) {
    const deg = startDeg + ((endDeg - startDeg) * i) / steps;
    pts.push(projectConePoint(lat, lon, deg, radiusKm));
  }
  return pts;
}

function clearCorridorCone() {
  if (!AppState.map) return;
  if (AppState.corridorCone) {
    AppState.map.removeLayer(AppState.corridorCone);
    AppState.corridorCone = null;
  }
  if (AppState.civilianZoneCone) {
    AppState.map.removeLayer(AppState.civilianZoneCone);
    AppState.civilianZoneCone = null;
  }
}

function drawCorridorCone(lat, lon, headingDeg) {
  if (!AppState.map || !window.L) return;
  clearCorridorCone();

  const policePts = buildSectorPoints(lat, lon, headingDeg, 5.0);
  AppState.corridorCone = L.polygon(policePts, {
    color: '#007AFF',
    weight: 1.8,
    dashArray: '6, 6',
    fillColor: '#007AFF',
    fillOpacity: 0.08,
    interactive: false
  }).addTo(AppState.map);

  const civPts = buildSectorPoints(lat, lon, headingDeg, 1.5);
  AppState.civilianZoneCone = L.polygon(civPts, {
    color: '#FF3B30',
    weight: 1.5,
    fillColor: '#FF3B30',
    fillOpacity: 0.11,
    interactive: false
  }).addTo(AppState.map);
}

function startCorridorStatsPolling() {
  fetchCorridorStats();
  if (AppState.statsInterval) clearInterval(AppState.statsInterval);
  AppState.statsInterval = setInterval(fetchCorridorStats, 10000);
}

async function fetchCorridorStats() {
  if (!AppState.token || !AppState.isOnDuty) return;
  const textEl = document.getElementById('policeCorridorStatsText');
  try {
    const url = `/api/alerts/corridor-stats?lat=${encodeURIComponent(AppState.coords.lat)}&lon=${encodeURIComponent(AppState.coords.lon)}`;
    const res = await fetch(url, {
      headers: { 'Authorization': `Bearer ${AppState.token}` }
    });
    if (!res.ok) return;
    const stats = await res.json();
    const o = stats.officersNearby || 0;
    const c = stats.civiliansNearby || 0;
    if (textEl) {
      textEl.textContent = `Nearby: ${o} officer${o === 1 ? '' : 's'} (5 km) · ${c} driver${c === 1 ? '' : 's'} (1.5 km)`;
    }
    if (Array.isArray(stats.nearbyOfficers)) {
      renderNearbyOfficerMarkers(stats.nearbyOfficers);
    }
  } catch (e) {}
}

function clearNearbyOfficerMarkers() {
  if (!AppState.map || !Array.isArray(AppState.nearbyOfficerMarkers)) return;
  AppState.nearbyOfficerMarkers.forEach(m => {
    try { AppState.map.removeLayer(m); } catch (e) {}
  });
  AppState.nearbyOfficerMarkers = [];
}

function renderNearbyOfficerMarkers(officers) {
  if (!AppState.map || !window.L) return;
  clearNearbyOfficerMarkers();

  officers.forEach(o => {
    if (o.latitude == null || o.longitude == null) return;
    const peerIcon = L.divIcon({
      className: 'peer-officer-pin',
      html: `<div style="background:#0A84FF;color:#fff;border:2px solid #fff;width:22px;height:22px;border-radius:50%;box-shadow:0 2px 8px rgba(10,132,255,0.45);display:flex;align-items:center;justify-content:center;font-size:11px;font-weight:800;">P</div>`,
      iconSize: [22, 22],
      iconAnchor: [11, 11]
    });
    const distLabel = o.distanceKm != null ? `${Number(o.distanceKm).toFixed(2)} km away` : 'On duty nearby';
    const marker = L.marker([o.latitude, o.longitude], { icon: peerIcon })
      .addTo(AppState.map)
      .bindPopup(`<b>${o.rank ? o.rank + ' ' : ''}${o.name || o.officerId}</b><br><small style="color:#007AFF;font-weight:600;">On duty · ${distLabel}</small>`);
    AppState.nearbyOfficerMarkers.push(marker);
  });
}

async function handleDismissAlert() {
  const alertId = AppState.currentIncomingAlert ? AppState.currentIncomingAlert.alertId : null;
  stopAlarmImmediately();

  if (!alertId) return;

  try {
    await fetch(`/api/alerts/${alertId}/dismiss`, {
      method: 'POST',
      headers: { 'Authorization': `Bearer ${AppState.token}` }
    });
    showToast('Alert dismissed.');
  } catch (e) {
    console.error('Dismiss error:', e);
  }
}

function showCustomDialog({ title, message, confirmText = 'OK', cancelText = 'Cancel', tone = 'blue', showCancel = true }) {
  return new Promise(resolve => {
    const overlay    = document.getElementById('cpDialogOverlay');
    const iconEl     = document.getElementById('cpDialogIcon');
    const titleEl    = document.getElementById('cpDialogTitle');
    const msgEl      = document.getElementById('cpDialogMessage');
    const actionsEl  = document.getElementById('cpDialogActions');
    const cancelBtn  = document.getElementById('cpDialogCancelBtn');
    const confirmBtn = document.getElementById('cpDialogConfirmBtn');

    if (!overlay || !confirmBtn) {
      resolve(true);
      return;
    }

    titleEl.textContent = title || 'ClearPath';
    msgEl.textContent = message || '';
    confirmBtn.textContent = confirmText;
    cancelBtn.textContent = cancelText;

    iconEl.className = `cp-dialog-icon cp-dialog-icon-${tone === 'danger' ? 'danger' : tone === 'success' ? 'success' : 'blue'}`;
    if (tone === 'success') {
      iconEl.innerHTML = `<svg width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round"><polyline points="20 6 9 17 4 12"/></svg>`;
    } else if (tone === 'danger') {
      iconEl.innerHTML = `<svg width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"><path d="M10.29 3.86L1.82 18a2 2 0 0 0 1.71 3h16.94a2 2 0 0 0 1.71-3L13.71 3.86a2 2 0 0 0-3.42 0z"/><line x1="12" y1="9" x2="12" y2="13"/><line x1="12" y1="17" x2="12.01" y2="17"/></svg>`;
    } else {
      iconEl.innerHTML = `<svg width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="12" r="10"/><line x1="12" y1="16" x2="12" y2="12"/><line x1="12" y1="8" x2="12.01" y2="8"/></svg>`;
    }

    confirmBtn.className = `cp-dialog-btn ${tone === 'danger' ? 'cp-dialog-btn-danger' : 'cp-dialog-btn-primary'}`;
    cancelBtn.style.display = showCancel ? '' : 'none';
    actionsEl.classList.toggle('single-action', !showCancel);

    const cleanup = (result) => {
      overlay.classList.remove('active');
      confirmBtn.onclick = null;
      cancelBtn.onclick = null;
      overlay.onclick = null;
      resolve(result);
    };

    confirmBtn.onclick = () => cleanup(true);
    cancelBtn.onclick  = () => cleanup(false);
    overlay.onclick    = (e) => { if (e.target === overlay && showCancel) cleanup(false); };
    overlay.classList.add('active');
  });
}

function showCustomConfirm(opts) {
  return showCustomDialog({ ...opts, showCancel: true });
}

function showCustomAlert(opts) {
  return showCustomDialog({ confirmText: 'OK', ...opts, showCancel: false });
}

window.showCustomConfirm = showCustomConfirm;
window.showCustomAlert = showCustomAlert;

function showToast(msg) {
  let toast = document.getElementById('appToastNotice');
  if (!toast) {
    toast = document.createElement('div');
    toast.id = 'appToastNotice';
    toast.className = 'app-toast-notice';
    document.body.appendChild(toast);
  }
  toast.textContent = msg;
  toast.classList.add('visible');
  clearTimeout(toast._timeout);
  toast._timeout = setTimeout(() => {
    toast.classList.remove('visible');
  }, 3500);
}

async function handleAmbulancePassed() {
  if (!AppState.activeSenderAlertId) return;

  try {
    await fetch(`/api/alerts/${AppState.activeSenderAlertId}/complete`, {
      method: 'POST',
      headers: { 'Authorization': `Bearer ${AppState.token}` }
    });
    document.getElementById('senderActiveStatus').style.display = 'none';
    AppState.activeSenderAlertId = null;
    if (AppState.ambulanceMarker) {
      AppState.map.removeLayer(AppState.ambulanceMarker);
      AppState.ambulanceMarker = null;
    }
    clearOfficerRouteLine();
    clearCorridorCone();
    showToast('Ambulance marked as passed. Route cleared.');
  } catch (e) {
    await showCustomAlert({
      title: 'Update Failed',
      message: 'Failed to update status. Please try again.',
      tone: 'danger'
    });
  }
}

async function checkActiveAlerts() {
  if (!AppState.token) return;
  try {
    const res = await fetch('/api/alerts/active', {
      headers: { 'Authorization': `Bearer ${AppState.token}` }
    });
    if (res.ok) {
      const list = await res.json();
      const nowMs = Date.now();
      const valid = Array.isArray(list)
        ? list.filter(a => !(a.expiresAt && Date.parse(a.expiresAt) <= nowMs))
        : [];
      if (valid.length > 0) {
        const first = valid[0];
        if (first.sender.id === AppState.officer.id) {
          AppState.activeSenderAlertId = first.alertId;
          const roadEl = document.getElementById('senderRoadLabel');
          const ackEl  = document.getElementById('senderAckCounter');
          if (roadEl) roadEl.textContent = `${first.roadName || 'Corridor'} (facing ${first.compassDirection})`;
          if (ackEl)  ackEl.textContent  = `${first.acknowledgedCount} / ${first.notifiedCount} acked`;
          document.getElementById('senderActiveStatus').style.display = 'block';
          subscribeToAlertUpdates(first.alertId);
          if (AppState.map && Array.isArray(first.routeCoords)) {
            drawOfficerRouteLine(first.routeCoords);
          }
          if (AppState.map && first.latitude != null && first.longitude != null) {
            drawCorridorCone(first.latitude, first.longitude, first.headingDeg || 0);
          }
        }
      }
    }
  } catch (e) {}
}

document.addEventListener('clearpath:wakelock', (e) => {
  const badge = document.getElementById('policeWakeLockBadge');
  if (badge) {
    badge.style.display = (e && e.detail && e.detail.active) ? 'inline-flex' : 'none';
  }
});

async function loadPoliceJunctionMarkers() {
  try {
    const res = await fetch('/api/junctions');
    if (!res.ok) return;
    const list = await res.json();
    AppState._policeJunctions = AppState._policeJunctions || {};
    if (Array.isArray(list)) {
      list.forEach(j => { AppState._policeJunctions[j.junctionCode] = j; });
      renderPoliceJunctionMarkers();
    }
  } catch (e) {}
}

function renderPoliceJunctionMarkers() {
  if (!AppState.map || !window.L || !AppState._policeJunctions) return;
  AppState._policeJunctionMarkers = AppState._policeJunctionMarkers || {};
  Object.values(AppState._policeJunctions).forEach(j => {
    const color = j.triggered ? '#1F9D4A' : '#FF9500';
    const label = j.triggered ? `${j.junctionCode} GREEN` : j.junctionCode;
    const icon = L.divIcon({
      className: 'junc-pin',
      html: `<div style="padding:2px 6px;border-radius:10px;background:${color};color:#fff;font-size:10px;font-weight:800;border:2px solid #fff;box-shadow:0 2px 6px rgba(0,0,0,0.35);white-space:nowrap;">${label}</div>`,
      iconSize: [42, 20],
      iconAnchor: [21, 10]
    });
    if (AppState._policeJunctionMarkers[j.junctionCode]) {
      AppState._policeJunctionMarkers[j.junctionCode].setIcon(icon);
    } else {
      AppState._policeJunctionMarkers[j.junctionCode] = L.marker([j.latitude, j.longitude], { icon })
        .addTo(AppState.map)
        .bindPopup(`${j.junctionCode}: ${j.name} (${j.command || 'CLEAR'})`);
    }
  });
}
