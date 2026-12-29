/* ═══════════════════════════════════════════════════════════════
   ClearPath — Ambulance Driver Console (V2V + Module 1 ESP32)
   Handles: driver login, hospital selection, live GPS corridor
            streaming, route map, and smart junction status.
═══════════════════════════════════════════════════════════════ */
'use strict';

(function () {
  let driverToken = localStorage.getItem('clearpath_driver_jwt') || null;
  let driverProfile = null;
  let driverLat = 13.0489;
  let driverLon = 80.1084;
  let selectedHospital = null;
  let selectedSeverity = 'CRITICAL';
  let activeTrip = null;
  let driverWatchId = null;
  let driverPingTimer = null;
  let driverMap = null;
  let driverAmbMarker = null;
  let driverHospMarker = null;
  let driverRouteLine = null;
  let driverJunctionMarkers = {};
  let driverJunctionState = {};
  let driverStomp = null;
  let simStepCursor = 0;

  function showDriverLogin() {
    sessionStorage.setItem('clearpath_ui_screen', 'driverLoginScreen');
    if (typeof showScreen === 'function') showScreen('driverLoginScreen');
  }

  function fillDriverCredentials(id) {
    const idEl = document.getElementById('driverIdInput');
    const pwEl = document.getElementById('driverPasswordInput');
    if (idEl) idEl.value = id;
    if (pwEl) pwEl.value = 'password123';
  }

  function setDriverSeverity(sev) {
    selectedSeverity = sev || 'CRITICAL';
    document.querySelectorAll('.driver-sev-btn').forEach(btn => {
      btn.classList.toggle('active', btn.getAttribute('data-sev') === selectedSeverity);
    });
  }

  window.showDriverLogin = showDriverLogin;
  window.fillDriverCredentials = fillDriverCredentials;
  window.setDriverSeverity = setDriverSeverity;
  window.selectHospitalByName = async function (query) {
    try {
      const headers = driverToken ? { 'Authorization': 'Bearer ' + driverToken } : {};
      const res = await fetch(`/api/trips/hospitals?q=${encodeURIComponent(query)}&lat=${driverLat}&lon=${driverLon}`, { headers });
      if (!res.ok) return;
      const list = await res.json();
      if (Array.isArray(list) && list.length > 0) {
        pickHospital(list[0]);
      }
    } catch (e) {}
  };

  let hospitalSearchTimer = null;
  let nearbyHospitalsList = [];
  let hospitalLoadSeq = 0;

  document.addEventListener('DOMContentLoaded', () => {
    bindDriverEvents();
    const role = localStorage.getItem('clearpath_role');
    if (role === 'AMBULANCE' && driverToken) {
      restoreDriverSession();
    } else if (sessionStorage.getItem('clearpath_ui_screen') === 'driverLoginScreen') {
      showDriverLogin();
    }
  });

  function bindDriverEvents() {
    document.getElementById('driverLoginBtn')?.addEventListener('click', handleDriverLogin);
    document.getElementById('driverLogoutBtn')?.addEventListener('click', confirmDriverLogout);
    document.getElementById('driverUseGpsBtn')?.addEventListener('click', refreshDriverGps);
    document.getElementById('driverHospitalSearchBtn')?.addEventListener('click', handleHospitalSearch);
    const hospIn = document.getElementById('driverHospitalSearchInput');
    if (hospIn) {
      hospIn.addEventListener('keydown', e => {
        if (e.key === 'Enter') { e.preventDefault(); handleHospitalSearch(); }
      });
      hospIn.addEventListener('input', () => {
        clearTimeout(hospitalSearchTimer);
        const val = hospIn.value.trim();
        if (val.length >= 2) {
          hospitalSearchTimer = setTimeout(() => handleHospitalSearch(), 350);
        } else {
          const box = document.getElementById('driverHospitalResults');
          if (box) box.style.display = 'none';
        }
      });
    }
    document.getElementById('driverStartTripBtn')?.addEventListener('click', handleStartTrip);
    document.getElementById('driverCompleteTripBtn')?.addEventListener('click', () => handleEndTrip('complete'));
    document.getElementById('driverCancelTripBtn')?.addEventListener('click', () => handleEndTrip('cancel'));
    document.getElementById('driverSimulateStepBtn')?.addEventListener('click', handleSimulateStepAlongRoute);
    document.getElementById('driverPinJ1HereBtn')?.addEventListener('click', handlePinJ1ToDriverGps);
    document.getElementById('driverTestJ1SetupBtn')?.addEventListener('click', handleToggleTestJ1);
    document.getElementById('driverTestJ1Btn')?.addEventListener('click', handleToggleTestJ1);

    const devBtn = document.getElementById('driverDevToggleBtn');
    if (devBtn) {
      devBtn.addEventListener('click', () => {
        const sel = document.getElementById('driverDevSelector');
        if (!sel) return;
        const hidden = sel.hasAttribute('hidden');
        if (hidden) sel.removeAttribute('hidden'); else sel.setAttribute('hidden', '');
      });
    }
  }

  async function handleDriverLogin() {
    const driverId = (document.getElementById('driverIdInput')?.value || '').trim();
    const password = document.getElementById('driverPasswordInput')?.value || '';
    const errEl = document.getElementById('driverLoginErrorMsg');
    if (!driverId || !password) {
      if (errEl) { errEl.textContent = 'Driver ID and password are required.'; errEl.hidden = false; }
      return;
    }
    const btn = document.getElementById('driverLoginBtn');
    if (btn) { btn.disabled = true; btn.textContent = 'Verifying…'; }
    try {
      const res = await fetch('/api/auth/driver/login', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ driverId, password })
      });
      const data = await res.json();
      if (!res.ok) {
        if (errEl) { errEl.textContent = data.message || 'Login failed.'; errEl.hidden = false; }
        return;
      }
      if (errEl) errEl.hidden = true;
      driverToken = data.token;
      driverProfile = data.profile;
      localStorage.setItem('clearpath_driver_jwt', driverToken);
      localStorage.setItem('clearpath_role', 'AMBULANCE');
      await enterDriverDash();
    } catch (e) {
      if (errEl) { errEl.textContent = 'Unable to connect to server.'; errEl.hidden = false; }
    } finally {
      if (btn) { btn.disabled = false; btn.textContent = 'Enter Driver Console →'; }
    }
  }

  async function restoreDriverSession() {
    try {
      const res = await fetch('/api/auth/driver/me', {
        headers: { 'Authorization': 'Bearer ' + driverToken }
      });
      if (!res.ok) {
        handleDriverLogout(true);
        return;
      }
      driverProfile = await res.json();
      await enterDriverDash();
    } catch (e) {
      handleDriverLogout(true);
    }
  }

  async function enterDriverDash() {
    if (typeof showScreen === 'function') showScreen('driverDashScreen');
    sessionStorage.setItem('clearpath_ui_screen', 'driverDashScreen');
    if (driverProfile) {
      const setTxt = (id, v) => { const el = document.getElementById(id); if (el) el.textContent = v || ''; };
      setTxt('driverNameDisplay', driverProfile.name);
      setTxt('driverTypeDisplay', driverProfile.ambulanceType);
      setTxt('driverPlateDisplay', driverProfile.vehiclePlate);
      setTxt('driverIdDisplay', driverProfile.driverId);
      const plateIn = document.getElementById('driverTripPlateInput');
      if (plateIn && driverProfile.vehiclePlate) plateIn.value = driverProfile.vehiclePlate;
    }

    // Check if this driver already has an active trip BEFORE loading setup chips
    try {
      const res = await fetch('/api/trips/current', {
        headers: { 'Authorization': 'Bearer ' + driverToken }
      });
      if (res.status === 200) {
        const trip = await res.json();
        await loadJunctions();
        connectDriverWebSocket();
        activateLiveTripView(trip);
        return;
      }
    } catch (e) {}

    showDriverSetupPanel();
    refreshDriverGps(true);
    loadNearbyHospitalsForDriver();
    await loadJunctions();
    connectDriverWebSocket();
  }

  function showDriverSetupPanel() {
    const setup = document.getElementById('driverSetupPanel');
    const active = document.getElementById('driverActivePanel');
    if (setup) setup.style.display = '';
    if (active) active.style.display = 'none';
    const st = document.getElementById('driverStatusText');
    if (st) st.textContent = 'Standby';
  }

  function refreshDriverGps(silent) {
    if (!navigator.geolocation) return;
    navigator.geolocation.getCurrentPosition(pos => {
      driverLat = pos.coords.latitude;
      driverLon = pos.coords.longitude;
      const lbl = document.getElementById('driverGpsLabel');
      if (lbl) lbl.textContent = `${driverLat.toFixed(4)}, ${driverLon.toFixed(4)} (Live GPS)`;
      loadNearbyHospitalsForDriver();
    }, err => {
      if (!silent && typeof showToast === 'function') {
        showToast('GPS unavailable — using default coordinates.');
      }
    }, { enableHighAccuracy: true, timeout: 6000 });
  }

  async function loadNearbyHospitalsForDriver() {
    const seq = ++hospitalLoadSeq;
    const reqLat = driverLat;
    const reqLon = driverLon;
    const chipsEl = document.getElementById('driverHospitalQuickChips');
    const hintEl  = document.getElementById('driverHospitalCityHint');
    try {
      const headers = driverToken ? { 'Authorization': 'Bearer ' + driverToken } : {};
      const res = await fetch(`/api/trips/hospitals?lat=${reqLat}&lon=${reqLon}`, { headers });
      if (!res.ok || seq !== hospitalLoadSeq) return;
      const items = await res.json();
      if (seq !== hospitalLoadSeq) return;
      nearbyHospitalsList = Array.isArray(items) ? items : [];
      if (hintEl) {
        hintEl.textContent = `Near ${reqLat.toFixed(2)}, ${reqLon.toFixed(2)}`;
      }
      if (!chipsEl) return;
      chipsEl.innerHTML = '';
      nearbyHospitalsList.slice(0, 5).forEach(h => {
        const btn = document.createElement('button');
        btn.type = 'button';
        btn.className = 'sim-btn' + (selectedHospital && selectedHospital.name === h.name ? ' active' : '');
        const distTxt = h.distanceKm != null ? ` (${h.distanceKm} km)` : '';
        btn.textContent = h.name + distTxt;
        btn.onclick = () => pickHospital(h);
        chipsEl.appendChild(btn);
      });
    } catch (e) {}
  }

  async function handleHospitalSearch() {
    const q = (document.getElementById('driverHospitalSearchInput')?.value || '').trim();
    const box = document.getElementById('driverHospitalResults');
    if (!box) return;
    try {
      const headers = driverToken ? { 'Authorization': 'Bearer ' + driverToken } : {};
      const res = await fetch(`/api/trips/hospitals?q=${encodeURIComponent(q)}&lat=${driverLat}&lon=${driverLon}`, { headers });
      const items = res.ok ? await res.json() : [];
      box.innerHTML = '';
      if (!items.length) {
        box.innerHTML = '<div class="picker-search-item"><span>No matching hospital found.</span></div>';
        box.style.display = 'flex';
        return;
      }
      items.forEach(h => {
        const btn = document.createElement('button');
        btn.type = 'button';
        btn.className = 'picker-search-item';
        const strong = document.createElement('strong');
        const distTxt = h.distanceKm != null ? ` · ${h.distanceKm} km` : '';
        strong.textContent = h.name + distTxt;
        const span = document.createElement('span');
        span.textContent = h.address || '';
        btn.appendChild(strong);
        btn.appendChild(span);
        btn.onclick = () => {
          pickHospital(h);
          box.style.display = 'none';
        };
        box.appendChild(btn);
      });
      box.style.display = 'flex';
    } catch (e) {}
  }

  function pickHospital(h) {
    if (!h || h.latitude == null || h.longitude == null) return;
    selectedHospital = h;
    const box = document.getElementById('driverSelectedHospitalBox');
    const nameEl = document.getElementById('driverSelectedHospitalName');
    const addrEl = document.getElementById('driverSelectedHospitalAddr');
    const searchEl = document.getElementById('driverHospitalSearchInput');
    const resultsBox = document.getElementById('driverHospitalResults');
    if (nameEl) nameEl.textContent = '✓ ' + h.name;
    const distTxt = h.distanceKm != null ? `${h.distanceKm} km away · ` : '';
    if (addrEl) addrEl.textContent = `${distTxt}${h.address || ''} (${Number(h.latitude).toFixed(4)}, ${Number(h.longitude).toFixed(4)})`;
    if (box) {
      box.style.display = 'block';
      box.style.background = '#E9FAEE';
      box.style.borderColor = '#34C759';
    }
    if (searchEl) searchEl.value = h.name;
    if (resultsBox) resultsBox.style.display = 'none';
    document.querySelectorAll('#driverHospitalQuickChips .sim-btn').forEach(b => {
      b.style.borderColor = b.textContent.startsWith(h.name) ? '#34C759' : '';
      b.style.background  = b.textContent.startsWith(h.name) ? '#E9FAEE' : '';
    });
  }

  async function handleStartTrip() {
    if (!selectedHospital) {
      const typed = (document.getElementById('driverHospitalSearchInput')?.value || '').trim();
      if (typed.length >= 2) {
        try {
          const r = await fetch(`/api/trips/hospitals?q=${encodeURIComponent(typed)}&lat=${driverLat}&lon=${driverLon}`);
          if (r.ok) {
            const list = await r.json();
            if (Array.isArray(list) && list.length > 0) {
              pickHospital(list[0]);
            }
          }
        } catch (e) {}
      }
    }
    if (!selectedHospital) {
      if (typeof showCustomAlert === 'function') {
        await showCustomAlert({ title: 'Select Hospital', message: 'Tap one of the nearby hospital chips or search and pick a hospital first.', tone: 'danger' });
      }
      return;
    }
    const btn = document.getElementById('driverStartTripBtn');
    if (btn) { btn.disabled = true; btn.textContent = 'Calculating OSRM route…'; }
    try {
      const payload = {
        originLat: driverLat,
        originLon: driverLon,
        hospitalName: selectedHospital.name,
        hospitalAddress: selectedHospital.address || '',
        hospitalLat: selectedHospital.latitude,
        hospitalLon: selectedHospital.longitude,
        ambulanceType: driverProfile?.ambulanceType || 'Emergency Ambulance',
        ambulancePlate: (document.getElementById('driverTripPlateInput')?.value || driverProfile?.vehiclePlate || '108').trim(),
        patientName: (document.getElementById('driverPatientName')?.value || '').trim(),
        patientAge: document.getElementById('driverPatientAge')?.value || null,
        patientCondition: document.getElementById('driverPatientCondition')?.value || '',
        patientSeverity: selectedSeverity,
        patientNotes: (document.getElementById('driverPatientNotes')?.value || '').trim()
      };
      const res = await fetch('/api/trips/start', {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          'Authorization': 'Bearer ' + driverToken
        },
        body: JSON.stringify(payload)
      });
      const data = await res.json();
      if (!res.ok) {
        if (typeof showCustomAlert === 'function') {
          await showCustomAlert({ title: 'Trip Start Failed', message: data.message || data.error || 'Error starting trip', tone: 'danger' });
        }
        return;
      }
      simStepCursor = 0;
      activateLiveTripView(data);
      subscribeDriverTripUpdates(data.tripId);
      startLiveDriverTelemetry();
    } catch (e) {
      if (typeof showToast === 'function') showToast('Unable to start trip. Check connection.');
    } finally {
      if (btn) { btn.disabled = false; btn.textContent = '🚑 Start Trip & Clear Route Corridor'; }
    }
  }

  function activateLiveTripView(trip) {
    activeTrip = trip;
    const setup = document.getElementById('driverSetupPanel');
    const active = document.getElementById('driverActivePanel');
    if (setup) setup.style.display = 'none';
    if (active) active.style.display = '';
    const st = document.getElementById('driverStatusText');
    if (st) st.textContent = 'Trip Live';

    updateLiveTripDom(trip);
    renderDriverMap(trip);
    renderJunctionStrip();
  }

  function updateLiveTripDom(trip) {
    const setTxt = (id, v) => { const el = document.getElementById(id); if (el) el.textContent = v; };
    setTxt('driverLiveHospitalName', trip.hospitalName || 'Hospital');
    setTxt('driverLiveRoadLabel', trip.currentRoadName || trip.originRoadName || 'Active Route');
    const remKm = typeof trip.remainingDistanceKm === 'number' ? trip.remainingDistanceKm : 0;
    setTxt('driverLiveRemainingKm', `${remKm.toFixed(1)} km`);
    const etaMin = trip.etaSeconds ? Math.max(1, Math.round(trip.etaSeconds / 60)) : 1;
    setTxt('driverLiveEta', `ETA ~${etaMin} min`);
    setTxt('driverOfficersNotified', String(trip.officersNotified || 0));
    setTxt('driverCiviliansNotified', String(trip.civiliansNotified || 0));

    const erBanner = document.getElementById('driverErStatusBanner');
    const erText = document.getElementById('driverErStatusText');
    if (erBanner && erText) {
      if (trip.erAcknowledged) {
        erBanner.style.display = 'block';
        erText.textContent = `🏥 ${trip.erAckBy || 'Hospital ER'} Confirmed: ${trip.erBayNote || 'Trauma Bay Ready'}`;
      } else {
        erBanner.style.display = 'none';
      }
    }
  }

  function renderDriverMap(trip) {
    const el = document.getElementById('driverTripMap');
    if (!el || !window.L) return;

    if (!driverMap) {
      driverMap = L.map('driverTripMap').setView([trip.currentLat, trip.currentLon], 14);
      L.tileLayer('https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png', { maxZoom: 19 }).addTo(driverMap);
    }
    setTimeout(() => driverMap && driverMap.invalidateSize(), 150);

    if (driverRouteLine) { driverMap.removeLayer(driverRouteLine); driverRouteLine = null; }
    if (Array.isArray(trip.routeCoords) && trip.routeCoords.length >= 2) {
      driverRouteLine = L.polyline(trip.routeCoords, { color: '#FF3B30', weight: 5, opacity: 0.9 }).addTo(driverMap);
    }

    const ambIcon = L.divIcon({
      className: 'amb-live-pin',
      html: '<div style="width:28px;height:28px;border-radius:50%;background:#FF3B30;color:#fff;border:3px solid #fff;box-shadow:0 2px 8px rgba(0,0,0,0.4);display:flex;align-items:center;justify-content:center;font-weight:800;font-size:13px;">A</div>',
      iconSize: [28, 28],
      iconAnchor: [14, 14]
    });
    if (driverAmbMarker) {
      driverAmbMarker.setLatLng([trip.currentLat, trip.currentLon]);
    } else {
      driverAmbMarker = L.marker([trip.currentLat, trip.currentLon], { icon: ambIcon }).addTo(driverMap);
    }

    const hospIcon = L.divIcon({
      className: 'hosp-live-pin',
      html: '<div style="width:28px;height:28px;border-radius:8px;background:#007AFF;color:#fff;border:2px solid #fff;box-shadow:0 2px 8px rgba(0,0,0,0.35);display:flex;align-items:center;justify-content:center;font-weight:800;font-size:13px;">H</div>',
      iconSize: [28, 28],
      iconAnchor: [14, 14]
    });
    if (driverHospMarker) {
      driverHospMarker.setLatLng([trip.hospitalLat, trip.hospitalLon]);
    } else {
      driverHospMarker = L.marker([trip.hospitalLat, trip.hospitalLon], { icon: hospIcon })
        .addTo(driverMap)
        .bindPopup(trip.hospitalName || 'Hospital');
    }

    driverMap.panTo([trip.currentLat, trip.currentLon]);
    renderDriverJunctionMarkers();
  }

  async function loadJunctions() {
    try {
      const res = await fetch('/api/junctions');
      if (!res.ok) return;
      const list = await res.json();
      if (Array.isArray(list)) {
        list.forEach(j => { driverJunctionState[j.junctionCode] = j; });
        renderJunctionStrip();
        renderDriverJunctionMarkers();
      }
    } catch (e) {}
  }

  function renderDriverJunctionMarkers() {
    if (!driverMap || !window.L) return;
    Object.values(driverJunctionState).forEach(j => {
      const color = j.triggered ? '#1F9D4A' : '#FF9500';
      const label = j.triggered ? `${j.junctionCode} GREEN` : j.junctionCode;
      const icon = L.divIcon({
        className: 'junc-pin',
        html: `<div style="padding:2px 7px;border-radius:10px;background:${color};color:#fff;font-size:11px;font-weight:800;border:2px solid #fff;box-shadow:0 2px 6px rgba(0,0,0,0.35);white-space:nowrap;">${label}</div>`,
        iconSize: [44, 22],
        iconAnchor: [22, 11]
      });
      if (driverJunctionMarkers[j.junctionCode]) {
        driverJunctionMarkers[j.junctionCode].setIcon(icon);
      } else {
        driverJunctionMarkers[j.junctionCode] = L.marker([j.latitude, j.longitude], { icon })
          .addTo(driverMap)
          .bindPopup(`${j.junctionCode}: ${j.name} (${j.command || 'CLEAR'})`);
      }
    });
  }

  function renderJunctionStrip() {
    const el = document.getElementById('driverJunctionStrip');
    if (!el) return;
    const list = Object.values(driverJunctionState).sort((a, b) => a.junctionCode.localeCompare(b.junctionCode));
    if (!list.length) { el.textContent = 'No junctions registered.'; return; }
    el.innerHTML = '';
    list.forEach(j => {
      const span = document.createElement('span');
      span.className = 'junction-chip' + (j.triggered ? ' triggered' : '');
      span.textContent = j.triggered ? `🟢 ${j.command} (${j.name})` : `🚦 ${j.junctionCode}: CLEAR`;
      el.appendChild(span);
    });
  }

  function connectDriverWebSocket() {
    if (driverStomp && driverStomp.connected) return;
    if (!window.SockJS || !window.Stomp) return;
    const socket = new SockJS('/ws');
    driverStomp = Stomp.over(socket);
    driverStomp.debug = null;
    driverStomp.connect({ 'Authorization': 'Bearer ' + driverToken }, () => {
      driverStomp.subscribe('/topic/junctions/all', msg => {
        try {
          const j = JSON.parse(msg.body);
          if (j && j.junctionCode) {
            driverJunctionState[j.junctionCode] = j;
            renderJunctionStrip();
            renderDriverJunctionMarkers();
            if (j.triggered && typeof showToast === 'function') {
              showToast(`🚦 ESP32 Signal ${j.command} activated!`);
            }
          }
        } catch (e) {}
      });
      if (activeTrip && activeTrip.tripId) {
        subscribeDriverTripUpdates(activeTrip.tripId);
      }
    }, () => {});
  }

  let driverTripSub = null;
  function subscribeDriverTripUpdates(tripId) {
    if (!driverStomp || !driverStomp.connected || !tripId) return;
    if (driverTripSub) { try { driverTripSub.unsubscribe(); } catch (e) {} driverTripSub = null; }
    driverTripSub = driverStomp.subscribe('/topic/trips/' + tripId, msg => {
      try {
        const data = JSON.parse(msg.body);
        if (data && data.tripId === tripId && activeTrip) {
          const prevEr = activeTrip.erAcknowledged;
          activeTrip = data;
          updateLiveTripDom(data);
          if (!prevEr && data.erAcknowledged && typeof showToast === 'function') {
            showToast(`🏥 ${data.erAckBy || 'Hospital ER'}: ${data.erBayNote || 'Trauma Bay Ready'}`);
          }
        }
      } catch (e) {}
    });
  }

  function startLiveDriverTelemetry() {
    stopLiveDriverTelemetry();
    if (navigator.geolocation) {
      driverWatchId = navigator.geolocation.watchPosition(pos => {
        driverLat = pos.coords.latitude;
        driverLon = pos.coords.longitude;
      }, () => {}, { enableHighAccuracy: true, maximumAge: 3000 });
    }
    driverPingTimer = setInterval(() => {
      if (activeTrip && driverToken) {
        sendTripGpsUpdate(driverLat, driverLon);
      }
    }, 4000);
  }

  function stopLiveDriverTelemetry() {
    if (driverWatchId !== null && navigator.geolocation) {
      navigator.geolocation.clearWatch(driverWatchId);
      driverWatchId = null;
    }
    if (driverPingTimer) {
      clearInterval(driverPingTimer);
      driverPingTimer = null;
    }
  }

  async function sendTripGpsUpdate(lat, lon) {
    if (!activeTrip || !driverToken) return;
    try {
      const res = await fetch(`/api/trips/${activeTrip.tripId}/location`, {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          'Authorization': 'Bearer ' + driverToken
        },
        body: JSON.stringify({ latitude: lat, longitude: lon })
      });
      if (res.ok) {
        const updated = await res.json();
        activeTrip = updated;
        updateLiveTripDom(updated);
        renderDriverMap(updated);
        await loadJunctions();
      }
    } catch (e) {}
  }

  async function handlePinJ1ToDriverGps() {
    if (!driverToken) return;
    try {
      const res = await fetch('/api/junctions', {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          'Authorization': 'Bearer ' + driverToken
        },
        body: JSON.stringify({
          junctionCode: 'J1',
          name: 'Demo Traffic Signal J1',
          roadName: 'Live Demo Location',
          latitude: driverLat,
          longitude: driverLon,
          triggerRadiusMeters: 1000.0
        })
      });
      if (res.ok) {
        await loadJunctions();
        if (typeof showToast === 'function') {
          showToast(`📍 Signal J1 moved to ${driverLat.toFixed(4)}, ${driverLon.toFixed(4)}`);
        }
      }
    } catch (e) {}
  }

  async function handleToggleTestJ1() {
    if (!driverToken) return;
    const j1 = driverJunctionState['J1'];
    const nextTrigger = !(j1 && j1.triggered);
    try {
      const res = await fetch(`/api/junctions/J1/test?trigger=${nextTrigger}`, {
        method: 'POST',
        headers: { 'Authorization': 'Bearer ' + driverToken }
      });
      if (res.ok) {
        const updated = await res.json();
        driverJunctionState['J1'] = updated;
        renderJunctionStrip();
        renderDriverJunctionMarkers();
        if (typeof showToast === 'function') {
          showToast(updated.triggered ? '🟢 J1 triggered -> TRIGGER:J1' : '🚦 J1 cleared -> CLEAR');
        }
      }
    } catch (e) {}
  }

  async function handleSimulateStepAlongRoute() {
    if (!activeTrip || !Array.isArray(activeTrip.routeCoords) || activeTrip.routeCoords.length < 2) return;
    const pts = activeTrip.routeCoords;
    const stepJump = Math.max(1, Math.floor(pts.length / 8));
    simStepCursor = Math.min(pts.length - 1, Math.max(simStepCursor + stepJump, (activeTrip.currentRouteIndex || 0) + stepJump));
    const nextPt = pts[simStepCursor];
    driverLat = nextPt[0];
    driverLon = nextPt[1];
    await sendTripGpsUpdate(driverLat, driverLon);
    if (typeof showToast === 'function') {
      showToast(`🚑 Moved along route (${simStepCursor + 1}/${pts.length})`);
    }
  }

  async function handleEndTrip(action) {
    if (!activeTrip || !driverToken) return;
    stopLiveDriverTelemetry();
    try {
      await fetch(`/api/trips/${activeTrip.tripId}/${action}`, {
        method: 'POST',
        headers: { 'Authorization': 'Bearer ' + driverToken }
      });
    } catch (e) {}
    activeTrip = null;
    if (driverMap) {
      driverMap.remove();
      driverMap = null;
      driverAmbMarker = null;
      driverHospMarker = null;
      driverRouteLine = null;
      driverJunctionMarkers = {};
    }
    await loadJunctions();
    showDriverSetupPanel();
    if (typeof showToast === 'function') {
      showToast(action === 'complete' ? '✓ Arrived at hospital — trip & signals cleared.' : 'Trip cancelled.');
    }
  }

  async function confirmDriverLogout() {
    if (typeof window.showCustomConfirm === 'function') {
      const ok = await window.showCustomConfirm({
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
    handleDriverLogout(false);
  }

  function handleDriverLogout(silent) {
    const isSilent = (silent === true);
    stopLiveDriverTelemetry();
    if (activeTrip && driverToken) {
      fetch(`/api/trips/${activeTrip.tripId}/cancel`, {
        method: 'POST',
        keepalive: true,
        headers: { 'Authorization': 'Bearer ' + driverToken }
      }).catch(() => {});
    }
    if (driverStomp) { try { driverStomp.disconnect(); } catch (e) {} driverStomp = null; }
    if (driverMap) {
      try { driverMap.remove(); } catch (e) {}
      driverMap = null;
      driverAmbMarker = null;
      driverHospMarker = null;
      driverRouteLine = null;
      driverJunctionMarkers = {};
    }
    activeTrip = null;
    driverToken = null;
    driverProfile = null;
    localStorage.removeItem('clearpath_driver_jwt');
    if (localStorage.getItem('clearpath_role') === 'AMBULANCE') {
      localStorage.removeItem('clearpath_role');
    }
    sessionStorage.removeItem('clearpath_ui_screen');
    if (!isSilent && typeof showRoleChooser === 'function') {
      showRoleChooser();
    }
  }
})();
