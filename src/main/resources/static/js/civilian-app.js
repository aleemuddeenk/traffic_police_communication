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
let civRouteLine   = null;
let civRouteHalo   = null;
let civClearedBannerTimer = null;
let civMyLat       = null;
let civMyLon       = null;
let civActiveAlert = null;    // current alert payload
let civDismissedAlertIds = new Set();
let civAlertExpireTimer  = null;
let civLang = (function () {
  try { return localStorage.getItem('clearpath_civ_lang') === 'ta' ? 'ta' : 'en'; } catch (e) { return 'en'; }
})();
let civWsOnlineState = false;
let civEmailOtpRequired = false;

async function syncCivOtpInputVisibility() {
  try {
    const res = await fetch('/api/auth/config');
    if (res.ok) {
      const cfg = await res.json();
      civEmailOtpRequired = Boolean(cfg && cfg.emailOtpRequired);
    }
  } catch (e) {}
  const phoneGroup = document.getElementById('civOtpPhoneGroup');
  if (phoneGroup) {
    phoneGroup.style.display = civEmailOtpRequired ? 'none' : '';
    if (civEmailOtpRequired) {
      const pEl = document.getElementById('civPhoneInput');
      if (pEl) pEl.value = '';
    }
  }
}

const CIV_I18N = {
  en: {
    logout: 'Logout',
    logOut: 'Log out',
    connecting: 'Connecting…',
    live: 'Live',
    reconnecting: 'Reconnecting…',
    monitoringActive: 'Monitoring Active',
    noAmbNearby: 'No ambulance nearby',
    noAmbBody: 'No ambulance alerts in your area right now. Live location sharing is active.',
    locating: 'Locating you…',
    allowLocation: 'Please allow location access to continue',
    sharingPrefix: 'Sharing — ',
    wakeAwake: '☀️ Screen Awake',
    voiceOn: '🔊 Voice Alerts: On',
    voiceMuted: '🔇 Voice Alerts: Muted',
    voiceSample: 'Voice alerts enabled. You will hear spoken ambulance warnings.',
    activeSession: 'Active Session',
    signedInAs: 'Signed in as',
    stopAlarmTop: 'OK — STOP ALARM',
    alertKicker: 'CLEARPATH V2V ALERT',
    alertTitle: 'AMBULANCE APPROACHING',
    distanceLabel: 'away and approaching',
    dirLabel: 'Direction',
    roadLabel: 'Road',
    statusLabel: 'Status',
    etaLabel: 'Arriving in',
    approaching: '● Approaching',
    giveWayHtml: '⚠️ <strong>MOVE LEFT AND GIVE WAY SAFELY</strong> — Do not make sudden or unsafe movements.',
    safetyHtml: '<strong>Please give way safely.</strong> Stay calm and pull to the side when clear.',
    mapTitle: 'Live V2V Proximity',
    mapChip: 'LIVE TRACKING',
    dismissBtn: "✓ OK — I'VE GIVEN WAY (STOP ALARM)",
    roadClearBanner: '✓ Road clear — thank you for giving way',
    switchAlertBtn: 'தமிழ்',
    dirFrom: (d) => 'From ' + d,
    formatDist: (m) => m >= 1000 ? (m / 1000).toFixed(1) + ' km' : m + ' m',
    formatEta: (sec) => {
      if (sec == null) return '—';
      if (sec < 60) return '< 1 min';
      const mins = Math.max(1, Math.round(sec / 60));
      return `~${mins} min`;
    }
  },
  ta: {
    logout: 'வெளியேறு',
    logOut: 'வெளியேறு',
    connecting: 'இணைக்கிறது…',
    live: 'நேரலை',
    reconnecting: 'மீண்டும் இணைக்கிறது…',
    monitoringActive: 'கண்காணிப்பு செயல்பாட்டில்',
    noAmbNearby: 'அருகில் ஆம்புலன்ஸ் இல்லை',
    noAmbBody: 'தற்போது உங்கள் பகுதியில் ஆம்புலன்ஸ் எச்சரிக்கைகள் இல்லை. நேரலை இருப்பிடப் பகிர்வு இயக்கத்தில் உள்ளது.',
    locating: 'உங்கள் இருப்பிடம் கண்டறியப்படுகிறது…',
    allowLocation: 'தொடர இருப்பிட அனுமதியை வழங்கவும்',
    sharingPrefix: 'பகிர்வு — ',
    wakeAwake: '☀️ திரை விழிப்பில்',
    voiceOn: '🔊 குரல் எச்சரிக்கை: இயக்கம்',
    voiceMuted: '🔇 குரல் எச்சரிக்கை: அமைதி',
    voiceSample: 'குரல் எச்சரிக்கைகள் இயக்கப்பட்டுள்ளன. ஆம்புலன்ஸ் வரும்போது தமிழில் அறிவிக்கப்படும்.',
    activeSession: 'செயலில் உள்ள அமர்வு',
    signedInAs: 'உள்நுழைந்த கணக்கு',
    stopAlarmTop: 'சரி — அலாரத்தை நிறுத்து',
    alertKicker: 'கிளியர்பாத் அவசர எச்சரிக்கை',
    alertTitle: 'ஆம்புலன்ஸ் வருகிறது',
    distanceLabel: 'தொலைவில் நெருங்குகிறது',
    dirLabel: 'திசை',
    roadLabel: 'சாலை',
    statusLabel: 'நிலை',
    etaLabel: 'வரும் நேரம்',
    approaching: '● நெருங்குகிறது',
    giveWayHtml: '⚠️ <strong>இடதுபுறம் ஒதுங்கி பாதுகாப்பாக வழி விடுங்கள்</strong> — அவசரமாகவோ ஆபத்தான முறையிலோ திருப்ப வேண்டாம்.',
    safetyHtml: '<strong>பாதுகாப்பாக வழி விடுங்கள்.</strong> பதற்றமின்றி பாதை தெளிவானதும் ஓரமாக நிறுத்தவும்.',
    mapTitle: 'நேரலை தொலைவு வரைபடம்',
    mapChip: 'நேரலை',
    dismissBtn: '✓ சரி — வழி விட்டுவிட்டேன் (நிறுத்து)',
    roadClearBanner: '✓ பாதை தெளிவாக உள்ளது — வழி விட்டமைக்கு நன்றி',
    switchAlertBtn: 'EN',
    dirFrom: (d) => {
      const m = {
        north: 'வடக்கிலிருந்து', south: 'தெற்கிலிருந்து', east: 'கிழக்கிலிருந்து', west: 'மேற்கிலிருந்து',
        northeast: 'வடகிழக்கிலிருந்து', northwest: 'வடமேற்கிலிருந்து',
        southeast: 'தென்கிழக்கிலிருந்து', southwest: 'தென்மேற்கிலிருந்து'
      };
      return m[String(d || '').trim().toLowerCase()] || (d || 'அருகில்');
    },
    formatDist: (m) => m >= 1000 ? (m / 1000).toFixed(1) + ' கி.மீ' : m + ' மீ',
    formatEta: (sec) => {
      if (sec == null) return '—';
      if (sec < 60) return '1 நிமிடத்திற்குள்';
      const mins = Math.max(1, Math.round(sec / 60));
      return `சுமார் ${mins} நிமிடம்`;
    }
  }
};

function civT() {
  return CIV_I18N[civLang === 'ta' ? 'ta' : 'en'];
}

/* ──────────────────────────────────────────────────────────────
   SCREEN NAVIGATION  (global — called from onclick / police code)
─────────────────────────────────────────────────────────────── */
function showRoleChooser() {
  document.documentElement.classList.remove('cp-restore-screen');
  sessionStorage.setItem('clearpath_ui_screen', 'roleChooserScreen');
  hideAllScreens();
  show('roleChooserScreen');
  // Kick off the canvas animation on the chooser
  if (window.startLoginCanvas) window.startLoginCanvas('loginMapCanvas');
}

function showPoliceLogin() {
  sessionStorage.setItem('clearpath_ui_screen', 'loginScreen');
  hideAllScreens();
  show('loginScreen');
}

function showCivilianLogin(preserveMode) {
  sessionStorage.setItem('clearpath_ui_screen', 'civilianLoginScreen');
  hideAllScreens();
  show('civilianLoginScreen');
  syncCivOtpInputVisibility();
  if (!preserveMode) {
    switchCivAuthTab('signin');
  }
  if (window.startLoginCanvas) window.startLoginCanvas('civLoginMapCanvas');
}

function saveCivSession(data, fallbackIdent) {
  civToken   = data.token;
  civProfile = data.profile || {};
  localStorage.setItem('clearpath_token',         civToken);
  localStorage.setItem('clearpath_role',          'CIVILIAN');
  localStorage.setItem('clearpath_auth_provider', data.authProvider || 'CLEARPATH_JWT');
  localStorage.setItem('clearpath_civ_phone',     (civProfile && (civProfile.email || civProfile.phoneNumber)) || fallbackIdent || 'Civilian');
  localStorage.setItem('clearpath_civ_profile',   JSON.stringify(civProfile));
  if (data.refreshToken) {
    localStorage.setItem('clearpath_refresh_token', data.refreshToken);
  }
  sessionStorage.setItem('clearpath_ui_screen', 'civilianDashScreen');
}

function switchCivAuthTab(tab) {
  hideCivError();
  hideCivSuccess();
  const tabsEl = document.getElementById('civAuthTabs');
  const signInTab = document.getElementById('civTabSignIn');
  const signUpTab = document.getElementById('civTabSignUp');
  const signInForm = document.getElementById('civSignInForm');
  const signUpForm = document.getElementById('civSignUpForm');
  const forgotForm = document.getElementById('civForgotForm');
  const otpOnlyForm = document.getElementById('civOtpOnlyForm');

  if (tabsEl) tabsEl.style.display = (tab === 'signin' || tab === 'signup') ? '' : 'none';
  if (signInTab) signInTab.classList.toggle('active', tab === 'signin');
  if (signUpTab) signUpTab.classList.toggle('active', tab === 'signup');

  if (signInForm) signInForm.style.display = tab === 'signin' ? '' : 'none';
  if (signUpForm) signUpForm.style.display = tab === 'signup' ? '' : 'none';
  if (forgotForm) forgotForm.style.display = tab === 'forgot' ? '' : 'none';
  if (otpOnlyForm) otpOnlyForm.style.display = tab === 'otp' ? '' : 'none';

  if (tab === 'signup') civBackToSignupStep1();
  if (tab === 'forgot') {
    const f1 = document.getElementById('civForgotStep1');
    const f2 = document.getElementById('civForgotStep2');
    if (f1) f1.style.display = '';
    if (f2) f2.style.display = 'none';
  }
}

function showCivForgotPassword() {
  switchCivAuthTab('forgot');
  const loginEmail = (document.getElementById('civLoginEmailInput')?.value || '').trim();
  const forgotInput = document.getElementById('civForgotEmailInput');
  if (loginEmail && forgotInput && !forgotInput.value) forgotInput.value = loginEmail;
}

function showCivOtpOnlyLogin() {
  switchCivAuthTab('otp');
  civGoBackToPhone();
  syncCivOtpInputVisibility();
}

function civBackToSignupStep1() {
  const s1 = document.getElementById('civSignUpStep1');
  const s2 = document.getElementById('civSignUpStep2');
  const db = document.getElementById('civSignupDemoOtpBox');
  if (s1) s1.style.display = '';
  if (s2) s2.style.display = 'none';
  if (db) db.style.display = 'none';
  hideCivError();
  hideCivSuccess();
}

window.showRoleChooser = showRoleChooser;
window.showPoliceLogin = showPoliceLogin;
window.showCivilianLogin = showCivilianLogin;
window.switchCivAuthTab = switchCivAuthTab;
window.showCivForgotPassword = showCivForgotPassword;
window.showCivOtpOnlyLogin = showCivOtpOnlyLogin;
window.civBackToSignupStep1 = civBackToSignupStep1;

function hideAllScreens() {
  const ids = [
    'roleChooserScreen','loginScreen','homeScreen',
    'dutyScreen','civilianLoginScreen','civilianDashScreen',
    'driverLoginScreen','driverDashScreen'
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
    try {
      civProfile = JSON.parse(localStorage.getItem('clearpath_civ_profile') || '{}');
    } catch (e) {
      civProfile = {};
    }
    launchCivilianDash();
    return;
  }

  if (savedToken && savedRole === 'POLICE') {
    // Police flow handled by clearpath-app.js — it reads the token itself
    return;
  }

  if (savedToken && savedRole === 'AMBULANCE') {
    // Driver flow handled by driver-app.js
    return;
  }

  const savedUi = sessionStorage.getItem('clearpath_ui_screen');
  if (savedUi === 'civilianLoginScreen') {
    showCivilianLogin();
    return;
  }
  if (savedUi === 'loginScreen') {
    showPoliceLogin();
    return;
  }
  if (savedUi === 'driverLoginScreen' && window.showDriverLogin) {
    window.showDriverLogin();
    return;
  }

  showRoleChooser();
});

/* ──────────────────────────────────────────────────────────────
   PASSWORD SIGN IN (Civilian DB + Supabase)
─────────────────────────────────────────────────────────────── */
document.getElementById('civPasswordLoginBtn')?.addEventListener('click', async () => {
  const email = (document.getElementById('civLoginEmailInput')?.value || '').trim();
  const password = document.getElementById('civLoginPasswordInput')?.value || '';

  if (!email || !password) {
    showCivError('Please enter your email address and password.');
    return;
  }

  setBtn('civPasswordLoginBtn', 'Signing in…', true);
  hideCivError();
  hideCivSuccess();

  try {
    const res = await fetch('/api/auth/civilian/login', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ email, password })
    });
    const data = await res.json();

    if (!res.ok) {
      showCivError(data.message || 'Incorrect email or password.');
      setBtn('civPasswordLoginBtn', 'Sign In →', false);
      return;
    }

    saveCivSession(data, email);
    setBtn('civPasswordLoginBtn', 'Sign In →', false);
    launchCivilianDash();
  } catch (e) {
    showCivError('Network error. Please check your connection.');
    setBtn('civPasswordLoginBtn', 'Sign In →', false);
  }
});

/* ──────────────────────────────────────────────────────────────
   SIGN UP FLOW (Name + Email + Password + Resend OTP)
─────────────────────────────────────────────────────────────── */
document.getElementById('civSignupSendOtpBtn')?.addEventListener('click', async () => {
  const fullName = (document.getElementById('civSignupNameInput')?.value || '').trim();
  const email    = (document.getElementById('civSignupEmailInput')?.value || '').trim();
  const phone    = (document.getElementById('civSignupPhoneInput')?.value || '').trim();
  const password = document.getElementById('civSignupPasswordInput')?.value || '';

  if (!email || !email.includes('@')) {
    showCivError('Please enter a valid email address.');
    return;
  }
  if (password.length < 6) {
    showCivError('Password must be at least 6 characters.');
    return;
  }

  setBtn('civSignupSendOtpBtn', 'Sending code…', true);
  hideCivError();
  hideCivSuccess();

  try {
    const res = await fetch('/api/auth/civilian/send-otp', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ email, phoneNumber: phone || null })
    });
    const data = await res.json();

    if (!res.ok) {
      showCivError(data.message || 'Could not send verification code.');
      setBtn('civSignupSendOtpBtn', 'Send Verification Code →', false);
      return;
    }

    document.getElementById('civSignupEmailDisplay').textContent = data.target || email;
    const noticeEl = document.getElementById('civSignupOtpSentNotice');
    if (noticeEl) {
      noticeEl.innerHTML = (data.deliveryChannel === 'RESEND_EMAIL' || data.deliveryChannel === 'EMAIL')
        ? 'Verification code sent to <strong>' + (data.target || email) + '</strong>. Check your inbox.'
        : (data.message || ('Code ready for <strong>' + (data.target || email) + '</strong>'));
    }

    const demoBox = document.getElementById('civSignupDemoOtpBox');
    if (data.demoOtp && demoBox) {
      demoBox.style.display = '';
      document.getElementById('civSignupDemoOtpVal').textContent = data.demoOtp;
    } else if (demoBox) {
      demoBox.style.display = 'none';
    }

    document.getElementById('civSignUpStep1').style.display = 'none';
    document.getElementById('civSignUpStep2').style.display = '';
    setBtn('civSignupSendOtpBtn', 'Send Verification Code →', false);
  } catch (e) {
    showCivError('Network error. Please check your connection.');
    setBtn('civSignupSendOtpBtn', 'Send Verification Code →', false);
  }
});

document.getElementById('civSignupConfirmBtn')?.addEventListener('click', async () => {
  const fullName = (document.getElementById('civSignupNameInput')?.value || '').trim();
  const email    = (document.getElementById('civSignupEmailInput')?.value || '').trim();
  const phone    = (document.getElementById('civSignupPhoneInput')?.value || '').trim();
  const password = document.getElementById('civSignupPasswordInput')?.value || '';
  const otp      = (document.getElementById('civSignupOtpInput')?.value || '').trim();

  if (!otp || otp.length < 4) {
    showCivError('Please enter the 6-digit verification code.');
    return;
  }

  setBtn('civSignupConfirmBtn', 'Creating account…', true);
  hideCivError();

  try {
    const res = await fetch('/api/auth/civilian/signup', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ fullName, email, phoneNumber: phone || null, password, otp })
    });
    const data = await res.json();

    if (!res.ok) {
      showCivError(data.message || 'Sign up failed. Check your code and try again.');
      setBtn('civSignupConfirmBtn', 'Verify & Create Account →', false);
      return;
    }

    saveCivSession(data, email);
    setBtn('civSignupConfirmBtn', 'Verify & Create Account →', false);
    launchCivilianDash();
  } catch (e) {
    showCivError('Network error. Please check your connection.');
    setBtn('civSignupConfirmBtn', 'Verify & Create Account →', false);
  }
});

/* ──────────────────────────────────────────────────────────────
   FORGOT PASSWORD / RESET PASSWORD FLOW (Resend + DB)
─────────────────────────────────────────────────────────────── */
document.getElementById('civForgotSendBtn')?.addEventListener('click', async () => {
  const email = (document.getElementById('civForgotEmailInput')?.value || '').trim();
  if (!email || !email.includes('@')) {
    showCivError('Please enter your registered email address.');
    return;
  }

  setBtn('civForgotSendBtn', 'Sending reset code…', true);
  hideCivError();
  hideCivSuccess();

  try {
    const res = await fetch('/api/auth/civilian/forgot-password', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ email })
    });
    const data = await res.json();

    if (!res.ok) {
      showCivError(data.message || 'Unable to send password reset code.');
      setBtn('civForgotSendBtn', 'Send Reset Code →', false);
      return;
    }

    document.getElementById('civForgotEmailDisplay').textContent = data.target || email;
    const noticeEl = document.getElementById('civForgotOtpSentNotice');
    if (noticeEl) {
      noticeEl.innerHTML = (data.deliveryChannel === 'RESEND_EMAIL' || data.deliveryChannel === 'EMAIL')
        ? 'Reset code sent to <strong>' + (data.target || email) + '</strong>. Check your inbox.'
        : (data.message || ('Reset code ready for <strong>' + (data.target || email) + '</strong>'));
    }

    const demoBox = document.getElementById('civForgotDemoOtpBox');
    if (data.demoOtp && demoBox) {
      demoBox.style.display = '';
      document.getElementById('civForgotDemoOtpVal').textContent = data.demoOtp;
    } else if (demoBox) {
      demoBox.style.display = 'none';
    }

    document.getElementById('civForgotStep1').style.display = 'none';
    document.getElementById('civForgotStep2').style.display = '';
    setBtn('civForgotSendBtn', 'Send Reset Code →', false);
  } catch (e) {
    showCivError('Network error. Please check your connection.');
    setBtn('civForgotSendBtn', 'Send Reset Code →', false);
  }
});

document.getElementById('civResetPasswordBtn')?.addEventListener('click', async () => {
  const email       = (document.getElementById('civForgotEmailInput')?.value || '').trim();
  const otp         = (document.getElementById('civForgotOtpInput')?.value || '').trim();
  const newPassword = document.getElementById('civForgotNewPasswordInput')?.value || '';

  if (!otp || otp.length < 4) {
    showCivError('Please enter the 6-digit reset code.');
    return;
  }
  if (newPassword.length < 6) {
    showCivError('New password must be at least 6 characters.');
    return;
  }

  setBtn('civResetPasswordBtn', 'Updating password…', true);
  hideCivError();

  try {
    const res = await fetch('/api/auth/civilian/reset-password', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ email, otp, newPassword })
    });
    const data = await res.json();

    if (!res.ok) {
      showCivError(data.message || 'Could not reset password. Check the code and try again.');
      setBtn('civResetPasswordBtn', 'Reset Password & Sign In →', false);
      return;
    }

    saveCivSession(data, email);
    setBtn('civResetPasswordBtn', 'Reset Password & Sign In →', false);
    launchCivilianDash();
  } catch (e) {
    showCivError('Network error. Please check your connection.');
    setBtn('civResetPasswordBtn', 'Reset Password & Sign In →', false);
  }
});

/* ──────────────────────────────────────────────────────────────
   OTP FLOW (Email OTP via Resend + Phone fallback -> Supabase Auth)
─────────────────────────────────────────────────────────────── */
document.getElementById('civSendOtpBtn')?.addEventListener('click', async () => {
  const email = (document.getElementById('civEmailInput')?.value || '').trim();
  const phone = civEmailOtpRequired ? '' : (document.getElementById('civPhoneInput')?.value || '').trim();
  if (civEmailOtpRequired && !email.includes('@')) {
    showCivError('Please enter your email address to receive the 6-digit verification code.');
    return;
  }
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
      const msg = (res.status === 502 && !email)
        ? 'Live email verification is active on this server. Please enter your email address above to receive the 6-digit code.'
        : (data.message || 'Could not send verification code. Please try again.');
      showCivError(msg);
      setBtn('civSendOtpBtn', 'Send Verification Code', false);
      return;
    }

    // Show OTP step
    const targetDisplay = data.target || email || phone;
    document.getElementById('civOtpPhoneDisplay').textContent = targetDisplay;
    const noticeEl = document.getElementById('civOtpSentNotice');
    if (noticeEl && (data.deliveryChannel === 'RESEND_EMAIL' || data.deliveryChannel === 'EMAIL')) {
      noticeEl.innerHTML = 'Verification code sent to <strong>' + targetDisplay + '</strong>. Check your inbox.';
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

    saveCivSession(data, email || phone);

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
  applyCivilianLanguage();
  updateCivStatus(civT().connecting, false);

  // Connect WebSocket
  connectCivilianWs();

  // Start location sharing & active-alert REST polling fallback
  startCivilianLocation();
  startCivilianAlertPolling();
  if (window.ClearPathWakeLock) window.ClearPathWakeLock.acquire('civilian');
  initCivilianVoiceAndWakeLockUi();

  // Logout handlers
  const topLogout = document.getElementById('civLogoutBtn');
  if (topLogout) topLogout.onclick = () => confirmCivilianLogout();
  const bottomLogout = document.getElementById('civBottomLogoutBtn');
  if (bottomLogout) bottomLogout.onclick = () => confirmCivilianLogout();
  const centerLogout = document.getElementById('civCenterLogoutBtn');
  if (centerLogout) centerLogout.onclick = () => confirmCivilianLogout();
  document.getElementById('civDismissAlertBtn').onclick = () => dismissCivAlert(true);

  // Display user email or phone cleanly
  const rawIdent = (civProfile && (civProfile.email || civProfile.phoneNumber || civProfile.phone))
    || localStorage.getItem('clearpath_civ_phone') || '';
  const cleanIdent = (rawIdent && String(rawIdent).trim() !== '.') ? String(rawIdent).trim() : 'Active Civilian';
  const phoneEl = document.getElementById('civUserPhoneDisplay');
  if (phoneEl) phoneEl.textContent = cleanIdent;
}

function updateCivStatus(text, online) {
  civWsOnlineState = Boolean(online);
  const chip = document.getElementById('civStatusChip');
  const dot  = chip?.querySelector('.status-dot');
  const txt  = document.getElementById('civStatusText');
  if (txt) {
    if (text === 'Connecting…') txt.textContent = civT().connecting;
    else if (text === 'Live') txt.textContent = civT().live;
    else if (text === 'Reconnecting…') txt.textContent = civT().reconnecting;
    else txt.textContent = text;
  }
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
            dismissCivAlert(false, true);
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
        civilianLogout(true);
        showCivError('Session expired. Please sign in again.');
        return;
      }
    }
    if (!res.ok) return;
    const alerts = await res.json();
    const nowMs = Date.now();
    const validAlerts = Array.isArray(alerts)
      ? alerts.filter(a => !(a.expiresAt && Date.parse(a.expiresAt) <= nowMs))
      : [];
    const nextAlert = validAlerts.find(a => !a.alertId || !civDismissedAlertIds.has(a.alertId));

    if (nextAlert) {
      showCivAlert(nextAlert);
    } else if (civActiveAlert) {
      dismissCivAlert(false, true);
    }
  } catch (e) { /* ignore transient network error */ }
}

function onCivilianAlert(frame) {
  try {
    const payload = JSON.parse(frame.body);
    if (payload.type === 'AMBULANCE_APPROACHING' || payload.status === 'ACTIVE' || payload.status === 'APPROACHING') {
      showCivAlert(payload);
    } else if (payload.status === 'EXPIRED' || payload.status === 'PASSED' || payload.type === 'ALERT_CLEARED') {
      dismissCivAlert(false, true);
    }
  } catch (e) { /* ignore */ }
}

/* ── Alert display ──────────────────────────────────────────── */
function showCivAlert(payload) {
  if (!payload) return;
  if (payload.alertId && civDismissedAlertIds.has(payload.alertId)) return;
  if (payload.expiresAt && Date.parse(payload.expiresAt) <= Date.now()) {
    dismissCivAlert(false);
    return;
  }

  const isSameAlert = civActiveAlert && civActiveAlert.alertId && payload.alertId && civActiveAlert.alertId === payload.alertId;
  civActiveAlert = payload;

  if (civAlertExpireTimer) {
    clearTimeout(civAlertExpireTimer);
    civAlertExpireTimer = null;
  }
  let remainingMs = 60000;
  if (payload.expiresAt) {
    const parsedExp = Date.parse(payload.expiresAt);
    if (!Number.isNaN(parsedExp)) {
      remainingMs = Math.max(500, Math.min(60000, parsedExp - Date.now()));
    }
  }
  civAlertExpireTimer = setTimeout(() => {
    dismissCivAlert(false);
  }, remainingMs);

  // Switch panels
  document.getElementById('civSafeState').style.display   = 'none';
  document.getElementById('civAlertState').style.display  = '';

  // Distance & ETA
  const metres = payload.distance != null ? payload.distance : Math.round((payload.distanceKm || 0) * 1000);
  const etaSec = payload.etaSeconds != null ? payload.etaSeconds : Math.max(10, Math.round((metres / 1000.0) * 100));
  document.getElementById('civDistanceNum').textContent = civT().formatDist(metres);
  const etaEl = document.getElementById('civEtaVal');
  if (etaEl) etaEl.textContent = civT().formatEta(etaSec);

  // "Move left and give way" prompt within short distance (<= 1 km / 1000 m)
  const giveWayPrompt = document.getElementById('civGiveWayPrompt');
  if (giveWayPrompt) {
    giveWayPrompt.style.display = metres <= 1000 ? 'block' : 'none';
  }

  // Direction (from, not to)
  const travelDir = payload.direction || payload.compassDirection;
  const fromDir = payload.approachingFrom || oppositeDirection(travelDir);
  document.getElementById('civAlertDirection').textContent = civT().dirFrom(fromDir);
  document.getElementById('civAlertRoad').textContent = payload.roadName || '—';
  document.getElementById('civAlertStatus').textContent = civT().approaching;

  // Map + Road route polyline
  const ambLat = payload.ambulanceLat != null ? payload.ambulanceLat : payload.latitude;
  const ambLon = payload.ambulanceLon != null ? payload.ambulanceLon : payload.longitude;
  if (ambLat != null && ambLon != null) {
    initCivAlertMap(ambLat, ambLon, payload.routeCoords);
  }

  // Audio siren, spoken voice guidance & vibration (update spoken message smoothly on 4s refresh)
  if (!isSameAlert) {
    if (window.ambulanceSiren) window.ambulanceSiren.start();
    else if (window.playSiren) window.playSiren();
    else if (navigator.vibrate) {
      try { navigator.vibrate([400, 200, 400, 200, 400]); } catch(e){}
    }
  }
  if (window.speakCivilianAmbulanceAlert) {
    window.speakCivilianAmbulanceAlert(fromDir, metres, payload.roadName);
  }
}

function dismissCivAlert(userInitiated = false, roadClearedNaturally = false) {
  if (civAlertExpireTimer) {
    clearTimeout(civAlertExpireTimer);
    civAlertExpireTimer = null;
  }
  const hadActiveAlert = Boolean(civActiveAlert);
  if (userInitiated && civActiveAlert && civActiveAlert.alertId) {
    civDismissedAlertIds.add(civActiveAlert.alertId);
  }
  civActiveAlert = null;
  const alertState = document.getElementById('civAlertState');
  if (alertState) alertState.style.display = 'none';
  const safeState = document.getElementById('civSafeState');
  if (safeState) safeState.style.display = '';

  const giveWayPrompt = document.getElementById('civGiveWayPrompt');
  if (giveWayPrompt) giveWayPrompt.style.display = 'none';

  if (civAlertMap) {
    if (civRouteLine) { civAlertMap.removeLayer(civRouteLine); civRouteLine = null; }
    if (civRouteHalo) { civAlertMap.removeLayer(civRouteHalo); civRouteHalo = null; }
  }

  if (window.stopAmbulanceAlarm) window.stopAmbulanceAlarm();
  else if (window.ambulanceSiren) window.ambulanceSiren.stop();
  else if (window.stopSiren) window.stopSiren();

  if ('vibrate' in navigator) {
    try {
      navigator.vibrate(0);
      navigator.vibrate([]);
    } catch(e){}
  }

  if (roadClearedNaturally && hadActiveAlert && civToken) {
    showCivRoadClearedBanner();
    if (window.playClearChime) window.playClearChime();
    if (window.speakRoadClearMessage) window.speakRoadClearMessage();
  }
}

function showCivRoadClearedBanner() {
  const el = document.getElementById('civClearedBanner');
  if (!el) return;
  el.textContent = civT().roadClearBanner;
  el.style.display = 'block';
  if (civClearedBannerTimer) clearTimeout(civClearedBannerTimer);
  civClearedBannerTimer = setTimeout(() => {
    el.style.display = 'none';
  }, 7000);
}

function initCivAlertMap(ambLat, ambLon, routeCoords) {
  const mapEl = document.getElementById('civAlertMap');
  if (!mapEl || !window.L) return;

  const centerLat = civMyLat || ambLat;
  const centerLon = civMyLon || ambLon;

  if (!civAlertMap) {
    civAlertMap = L.map('civAlertMap', { zoomControl: false, attributionControl: false });
    L.tileLayer('https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png').addTo(civAlertMap);
  }

  civAlertMap.setView([centerLat, centerLon], 15);

  if (civRouteLine) { civAlertMap.removeLayer(civRouteLine); civRouteLine = null; }
  if (civRouteHalo) { civAlertMap.removeLayer(civRouteHalo); civRouteHalo = null; }
  if (Array.isArray(routeCoords) && routeCoords.length >= 2) {
    civRouteHalo = L.polyline(routeCoords, {
      color: '#007AFF', weight: 8, opacity: 0.25, lineCap: 'round', lineJoin: 'round'
    }).addTo(civAlertMap);
    civRouteLine = L.polyline(routeCoords, {
      color: '#FF3B30', weight: 4, opacity: 0.92, lineCap: 'round', lineJoin: 'round'
    }).addTo(civAlertMap);
  }

  // Ambulance marker (red)
  if (civAmbMarker) civAmbMarker.remove();
  const ambIcon = L.divIcon({
    html: '<div style="background:#FF3B30;width:16px;height:16px;border-radius:50%;border:3px solid #fff;box-shadow:0 0 10px rgba(255,59,48,.7);"></div>',
    iconAnchor: [8, 8], className: ''
  });
  civAmbMarker = L.marker([ambLat, ambLon], { icon: ambIcon })
    .bindPopup('Ambulance location').addTo(civAlertMap);

  // My position marker (blue)
  if (civMyLat && civMyLon) {
    if (civMeMarker) civMeMarker.remove();
    const meIcon = L.divIcon({
      html: '<div style="background:#007AFF;width:13px;height:13px;border-radius:50%;border:2.5px solid #fff;box-shadow:0 2px 6px rgba(0,122,255,.45);"></div>',
      iconAnchor: [6, 6], className: ''
    });
    civMeMarker = L.marker([civMyLat, civMyLon], { icon: meIcon })
      .bindPopup('Your location').addTo(civAlertMap);

    try {
      const bounds = L.latLngBounds([[ambLat, ambLon], [civMyLat, civMyLon]]);
      civAlertMap.fitBounds(bounds.pad(0.28), { maxZoom: 16 });
    } catch (e) {}
  }
}

/* ── Location sharing ───────────────────────────────────────── */
function startCivilianLocation() {
  const locText = document.getElementById('civLocationText');
  const locDot = document.getElementById('civLocationDot');

  if (!navigator.geolocation) {
    if (locText) locText.textContent = civT().allowLocation;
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
        locText.textContent = civT().sharingPrefix + civMyLat.toFixed(4) + ', ' + civMyLon.toFixed(4);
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
        locText.textContent = civT().allowLocation;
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

  // Mark inactive on server immediately (keepalive survives tab navigation/close)
  if (civToken) {
    fetch('/api/civilian/location/stop', {
      method: 'DELETE',
      keepalive: true,
      headers: { 'Authorization': 'Bearer ' + civToken }
    }).catch(() => {});
  }
}

/* ── Logout ─────────────────────────────────────────────────── */
async function confirmCivilianLogout() {
  if (typeof window.showCustomConfirm === 'function') {
    const ok = await window.showCustomConfirm({
      title: civLang === 'ta' ? 'வெளியேறவா?' : 'Log out?',
      message: civLang === 'ta'
        ? 'நிச்சயமாக வெளியேற விரும்புகிறீர்களா? நேரலை இருப்பிடப் பகிர்வு நிறுத்தப்படும்.'
        : 'Are you sure you want to log out?',
      confirmText: civLang === 'ta' ? 'வெளியேறு' : 'Log out',
      cancelText: civLang === 'ta' ? 'ரத்து' : 'Cancel',
      tone: 'danger'
    });
    if (!ok) return;
  } else if (!window.confirm('Are you sure you want to log out?')) {
    return;
  }
  civilianLogout(false);
}

function civilianLogout(stayOnCivilianLogin = false) {
  if (window.stopAmbulanceAlarm) window.stopAmbulanceAlarm();
  else if (window.ambulanceSiren) window.ambulanceSiren.stop();
  if ('vibrate' in navigator) {
    try { navigator.vibrate(0); navigator.vibrate([]); } catch(e){}
  }

  stopCivilianLocation();
  if (window.ClearPathWakeLock) window.ClearPathWakeLock.release('civilian');
  if (civStompClient) { try { civStompClient.disconnect(); } catch(e){} }
  localStorage.removeItem('clearpath_token');
  localStorage.removeItem('clearpath_role');
  localStorage.removeItem('clearpath_auth_provider');
  localStorage.removeItem('clearpath_refresh_token');
  localStorage.removeItem('clearpath_civ_profile');
  localStorage.removeItem('clearpath_civ_phone');
  civToken = civProfile = civStompClient = civActiveAlert = null;
  civDismissedAlertIds.clear();
  dismissCivAlert(false);
  if (stayOnCivilianLogin === true) {
    showCivilianLogin();
  } else {
    sessionStorage.removeItem('clearpath_ui_screen');
    showRoleChooser();
  }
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
  hideCivSuccess();
  const el = document.getElementById('civLoginErrorMsg');
  if (!el) return;
  el.textContent = msg;
  el.hidden = false;
}
function hideCivError() {
  const el = document.getElementById('civLoginErrorMsg');
  if (el) el.hidden = true;
}
function showCivSuccess(msg) {
  hideCivError();
  const el = document.getElementById('civLoginSuccessMsg');
  if (!el) return;
  el.textContent = msg;
  el.hidden = false;
}
function hideCivSuccess() {
  const el = document.getElementById('civLoginSuccessMsg');
  if (el) el.hidden = true;
}

function setBtn(id, label, disabled) {
  const btn = document.getElementById(id);
  if (!btn) return;
  btn.textContent = label;
  btn.disabled = disabled;
}

function syncCivilianVoiceUi() {
  const voiceBtn = document.getElementById('civVoiceToggleBtn');
  if (!voiceBtn || !window.clearPathVoice) return;
  if (!window.clearPathVoice.isSupported()) {
    voiceBtn.style.display = 'none';
    return;
  }
  const enabled = window.clearPathVoice.isEnabled();
  voiceBtn.textContent = enabled ? civT().voiceOn : civT().voiceMuted;
  voiceBtn.classList.toggle('muted', !enabled);
  voiceBtn.setAttribute('aria-pressed', enabled ? 'true' : 'false');
}

function applyCivilianLanguage() {
  const t = civT();
  const enBtn = document.getElementById('civLangEnBtn');
  const taBtn = document.getElementById('civLangTaBtn');
  if (enBtn) enBtn.classList.toggle('active', civLang === 'en');
  if (taBtn) taBtn.classList.toggle('active', civLang === 'ta');

  const setText = (id, val) => { const el = document.getElementById(id); if (el) el.textContent = val; };
  const setHtml = (id, val) => { const el = document.getElementById(id); if (el) el.innerHTML = val; };

  setText('civLogoutBtnText', t.logout);
  setText('civCenterLogoutText', t.logOut);
  setText('civStandbyKicker', t.monitoringActive);
  setText('civSafeTitle', t.noAmbNearby);
  setText('civSafeBody', t.noAmbBody);
  setText('civWakeLockPill', t.wakeAwake);
  setText('civSessionKicker', t.activeSession);
  setText('civSignedInLabel', t.signedInAs);
  setText('civTopStopText', t.stopAlarmTop);
  setText('civAlertKicker', t.alertKicker);
  setText('civAlertTitle', t.alertTitle);
  setText('civDistanceLabel', t.distanceLabel);
  setText('civDirLabel', t.dirLabel);
  setText('civRoadLabel', t.roadLabel);
  setText('civStatusDetailLabel', t.statusLabel);
  setText('civAlertStatus', t.approaching);
  setHtml('civGiveWayPrompt', t.giveWayHtml);
  setHtml('civSafetyNotice', t.safetyHtml);
  setText('civMapTitle', t.mapTitle);
  setText('civMapChip', t.mapChip);
  setText('civDismissAlertBtn', t.dismissBtn);
  setText('civAlertLangBtn', t.switchAlertBtn);
  setText('civEtaLabel', t.etaLabel);
  const clearedEl = document.getElementById('civClearedBanner');
  if (clearedEl && clearedEl.style.display !== 'none') {
    clearedEl.textContent = t.roadClearBanner;
  }

  const locEl = document.getElementById('civLocationText');
  if (locEl) {
    if (civMyLat && civMyLon) {
      locEl.textContent = t.sharingPrefix + civMyLat.toFixed(4) + ', ' + civMyLon.toFixed(4);
    } else if (!navigator.geolocation) {
      locEl.textContent = t.allowLocation;
    } else {
      locEl.textContent = t.locating;
    }
  }

  const statusTxt = document.getElementById('civStatusText');
  if (statusTxt) {
    statusTxt.textContent = civWsOnlineState ? t.live : t.connecting;
  }

  syncCivilianVoiceUi();

  if (civActiveAlert) {
    const metres = civActiveAlert.distance != null
      ? civActiveAlert.distance
      : Math.round((civActiveAlert.distanceKm || 0) * 1000);
    const travelDir = civActiveAlert.direction || civActiveAlert.compassDirection;
    const fromDir = civActiveAlert.approachingFrom || oppositeDirection(travelDir);
    const etaSec = civActiveAlert.etaSeconds != null
      ? civActiveAlert.etaSeconds
      : Math.max(10, Math.round((metres / 1000.0) * 100));
    setText('civDistanceNum', t.formatDist(metres));
    setText('civEtaVal', t.formatEta(etaSec));
    setText('civAlertDirection', t.dirFrom(fromDir));
    if (window.speakCivilianAmbulanceAlert && window.clearPathVoice && window.clearPathVoice.isActive) {
      window.clearPathVoice.stop();
      window.speakCivilianAmbulanceAlert(fromDir, metres, civActiveAlert.roadName);
    }
  }
}

function setCivilianLanguage(lang) {
  civLang = lang === 'ta' ? 'ta' : 'en';
  if (window.clearPathVoice) {
    window.clearPathVoice.setLanguage(civLang);
  } else {
    try { localStorage.setItem('clearpath_civ_lang', civLang); } catch (e) {}
  }
  applyCivilianLanguage();
}

function toggleCivilianLanguage() {
  setCivilianLanguage(civLang === 'ta' ? 'en' : 'ta');
}

window.setCivilianLanguage = setCivilianLanguage;
window.toggleCivilianLanguage = toggleCivilianLanguage;

function initCivilianVoiceAndWakeLockUi() {
  const voiceBtn = document.getElementById('civVoiceToggleBtn');

  if (voiceBtn && !voiceBtn.dataset.boundVoice) {
    voiceBtn.dataset.boundVoice = '1';
    voiceBtn.onclick = () => {
      if (!window.clearPathVoice) return;
      const next = !window.clearPathVoice.isEnabled();
      window.clearPathVoice.setEnabled(next);
      syncCivilianVoiceUi();
      if (next) {
        window.clearPathVoice.warmUp();
        window.clearPathVoice.speakOnce(civT().voiceSample, civLang);
      }
    };
  }
  applyCivilianLanguage();

  const wakePill = document.getElementById('civWakeLockPill');
  const syncWakeUi = (active) => {
    if (!wakePill) return;
    wakePill.style.display = active ? 'inline-flex' : 'none';
  };
  if (window.ClearPathWakeLock) {
    syncWakeUi(window.ClearPathWakeLock.isActive());
    if (!window._civWakeBound) {
      window._civWakeBound = true;
      document.addEventListener('clearpath:wakelock', (e) => {
        syncWakeUi(Boolean(e && e.detail && e.detail.active));
      });
    }
  }
}
