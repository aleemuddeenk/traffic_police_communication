// Shared Render Backend URL (same backend used by Traffic Police, Civilians, Driver, and ESP32)
(function () {
  var params = new URLSearchParams(window.location.search);
  var override = params.get('api');
  if (override) {
    try { localStorage.setItem('clearpath_hosp_api', override); } catch (e) {}
  }
  var saved = null;
  try { saved = localStorage.getItem('clearpath_hosp_api'); } catch (e) {}
  window.CLEARPATH_BACKEND_URL = (saved || 'https://clearpath-m8dk.onrender.com').replace(/\/+$/, '');
})();
