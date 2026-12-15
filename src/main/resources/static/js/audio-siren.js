/**
 * ClearPath Web Audio Emergency Siren Synthesizer, Spoken Voice Alerts & Screen Wake Lock
 * - Generates an authentic alternating ambulance siren (960 Hz <-> 770 Hz)
 * - Announces spoken directional & safety alerts via Web Speech API (ducks siren while speaking)
 * - Keeps the phone screen awake via Screen Wake Lock API during active duty/monitoring
 */
class SirenSynthesizer {
  constructor() {
    this.audioCtx = null;
    this.oscillator = null;
    this.gainNode = null;
    this.activeOscillators = [];
    this.isPlaying = false;
    this.timerId = null;
    this.vibrateInterval = null;
    this.autoStopTimer = null;
  }

  init() {
    if (!this.audioCtx) {
      const AudioContextClass = window.AudioContext || window.webkitAudioContext;
      if (AudioContextClass) {
        this.audioCtx = new AudioContextClass();
      }
    }
    if (this.audioCtx && this.audioCtx.state === 'suspended') {
      try {
        this.audioCtx.resume();
      } catch (e) {}
    }
  }

  duck(isDucked) {
    if (!this.gainNode || !this.audioCtx || !this.isPlaying) return;
    try {
      const now = this.audioCtx.currentTime;
      this.gainNode.gain.setTargetAtTime(isDucked ? 0.16 : 0.8, now, 0.08);
    } catch (e) {}
  }

  start() {
    this.init();
    if (!this.audioCtx) {
      console.warn('Web Audio API not supported on this device');
    }

    if (this.isPlaying) return;
    this.isPlaying = true;

    // Safety auto-stop after 60s so battery isn't drained if phone is unattended
    if (this.autoStopTimer) clearTimeout(this.autoStopTimer);
    this.autoStopTimer = setTimeout(() => {
      this.stop();
    }, 60000);

    try {
      if (this.audioCtx) {
        this.gainNode = this.audioCtx.createGain();
        this.gainNode.gain.setValueAtTime(0.8, this.audioCtx.currentTime);
        this.gainNode.connect(this.audioCtx.destination);

        const osc = this.audioCtx.createOscillator();
        osc.type = 'sawtooth';
        this.oscillator = osc;
        this.activeOscillators.push(osc);

        // Start alternating Hi-Lo Ambulance Siren (960 Hz <-> 770 Hz)
        let hiTone = true;
        const switchTone = () => {
          if (!this.isPlaying || !this.oscillator || !this.audioCtx) return;
          const targetFreq = hiTone ? 960 : 770;
          const now = this.audioCtx.currentTime;
          this.oscillator.frequency.cancelScheduledValues(now);
          this.oscillator.frequency.setTargetAtTime(targetFreq, now, 0.04);
          hiTone = !hiTone;
          this.timerId = setTimeout(switchTone, 500); // 0.5s cadence
        };

        osc.frequency.setValueAtTime(960, this.audioCtx.currentTime);
        osc.connect(this.gainNode);
        osc.start();
        switchTone();
      }

      // Trigger continuous phone vibration
      if ('vibrate' in navigator) {
        try {
          navigator.vibrate([500, 200, 500, 200, 500]);
        } catch (e) {}

        if (this.vibrateInterval) clearInterval(this.vibrateInterval);
        this.vibrateInterval = setInterval(() => {
          if (this.isPlaying && 'vibrate' in navigator) {
            try {
              navigator.vibrate([500, 200, 500, 200, 500]);
            } catch (e) {}
          } else {
            if (this.vibrateInterval) {
              clearInterval(this.vibrateInterval);
              this.vibrateInterval = null;
            }
          }
        }, 1500);
      }
    } catch (e) {
      console.error('Failed to start audio siren:', e);
    }
  }

  stop() {
    const wasPlaying = this.isPlaying || this.vibrateInterval !== null || this.oscillator !== null;
    this.isPlaying = false;

    if (this.autoStopTimer) {
      clearTimeout(this.autoStopTimer);
      this.autoStopTimer = null;
    }
    if (this.timerId) {
      clearTimeout(this.timerId);
      this.timerId = null;
    }
    if (this.vibrateInterval) {
      clearInterval(this.vibrateInterval);
      this.vibrateInterval = null;
    }

    // Cancel device vibration only when siren/vibration was active
    if (wasPlaying && 'vibrate' in navigator) {
      try {
        navigator.vibrate(0);
        navigator.vibrate([]);
      } catch (e) {}
    }

    if (this.gainNode && this.audioCtx) {
      try {
        this.gainNode.gain.cancelScheduledValues(this.audioCtx.currentTime);
        this.gainNode.gain.setValueAtTime(0, this.audioCtx.currentTime);
        this.gainNode.disconnect();
      } catch (e) {}
      this.gainNode = null;
    }

    while (this.activeOscillators.length > 0) {
      const osc = this.activeOscillators.pop();
      try {
        osc.stop();
        osc.disconnect();
      } catch (e) {}
    }

    if (this.oscillator) {
      try {
        this.oscillator.stop();
        this.oscillator.disconnect();
      } catch (e) {}
      this.oscillator = null;
    }

    if (this.audioCtx && this.audioCtx.state === 'running') {
      try {
        this.audioCtx.suspend();
      } catch (e) {}
    }
  }
}

/* ── Spoken Voice Alert Manager (Web Speech API) ────────────── */
class VoiceAlertManager {
  constructor() {
    this.repeatTimer = null;
    this.safetyTimer = null;
    this.activeMessage = null;
    this.isActive = false;
  }

  isSupported() {
    return typeof window !== 'undefined' && 'speechSynthesis' in window && typeof SpeechSynthesisUtterance !== 'undefined';
  }

  isEnabled() {
    try {
      return localStorage.getItem('clearpath_voice_alerts') !== 'off';
    } catch (e) {
      return true;
    }
  }

  getLanguage() {
    try {
      return localStorage.getItem('clearpath_civ_lang') === 'ta' ? 'ta' : 'en';
    } catch (e) {
      return 'en';
    }
  }

  setLanguage(lang) {
    const normalized = lang === 'ta' ? 'ta' : 'en';
    try {
      localStorage.setItem('clearpath_civ_lang', normalized);
    } catch (e) {}
    return normalized;
  }

  setEnabled(enabled) {
    try {
      localStorage.setItem('clearpath_voice_alerts', enabled ? 'on' : 'off');
    } catch (e) {}
    if (!enabled) this.stop();
  }

  warmUp() {
    if (!this.isSupported()) return;
    try {
      window.speechSynthesis.getVoices();
    } catch (e) {}
  }

  speakOnce(text, langOverride = null) {
    if (!this.isSupported() || !this.isEnabled() || !text) return;
    try {
      window.speechSynthesis.cancel();
      const lang = langOverride === 'ta' || (langOverride === null && this.getLanguage() === 'ta') ? 'ta' : 'en';
      const utter = new SpeechSynthesisUtterance(text);
      utter.lang = lang === 'ta' ? 'ta-IN' : 'en-IN';
      utter.rate = lang === 'ta' ? 0.96 : 1.02;
      utter.pitch = 1.04;
      utter.volume = 1.0;

      const voices = window.speechSynthesis.getVoices() || [];
      const preferred = lang === 'ta'
        ? (voices.find(v => v.lang && v.lang.toLowerCase().startsWith('ta-in'))
          || voices.find(v => v.lang && v.lang.toLowerCase().startsWith('ta')))
        : (voices.find(v => v.lang && v.lang.toLowerCase().startsWith('en-in'))
          || voices.find(v => v.lang && v.lang.toLowerCase().startsWith('en')));
      if (preferred) utter.voice = preferred;

      utter.onstart = () => {
        if (window.ambulanceSiren) window.ambulanceSiren.duck(true);
      };
      const restore = () => {
        if (window.ambulanceSiren) window.ambulanceSiren.duck(false);
      };
      utter.onend = restore;
      utter.onerror = restore;

      window.speechSynthesis.speak(utter);
    } catch (e) {
      if (window.ambulanceSiren) window.ambulanceSiren.duck(false);
    }
  }

  startLoop(text) {
    this.stop();
    if (!this.isSupported() || !this.isEnabled() || !text) return;
    this.activeMessage = text;
    this.isActive = true;

    // Slight delay so initial siren sweep catches attention, then voice announces clearly
    this.speakOnce(text);
    this.repeatTimer = setInterval(() => {
      if (this.isActive && this.activeMessage) {
        this.speakOnce(this.activeMessage);
      }
    }, 9500);

    // Match siren 60s battery safety cap
    this.safetyTimer = setTimeout(() => this.stop(), 60000);
  }

  updateMessage(text) {
    if (this.isActive && text) {
      this.activeMessage = text;
    }
  }

  stop() {
    this.isActive = false;
    this.activeMessage = null;
    if (this.repeatTimer) {
      clearInterval(this.repeatTimer);
      this.repeatTimer = null;
    }
    if (this.safetyTimer) {
      clearTimeout(this.safetyTimer);
      this.safetyTimer = null;
    }
    if (this.isSupported()) {
      try {
        window.speechSynthesis.cancel();
      } catch (e) {}
    }
    if (window.ambulanceSiren) window.ambulanceSiren.duck(false);
  }
}

/* ── Screen Wake Lock Manager ───────────────────────────────── */
class WakeLockManager {
  constructor() {
    this.sentinel = null;
    this.activeOwners = new Set();
    this.listeners = new Set();
  }

  isSupported() {
    return typeof navigator !== 'undefined' && 'wakeLock' in navigator && typeof navigator.wakeLock.request === 'function';
  }

  isActive() {
    return Boolean(this.sentinel && !this.sentinel.released);
  }

  onChange(fn) {
    if (typeof fn === 'function') this.listeners.add(fn);
  }

  notify() {
    const state = { supported: this.isSupported(), active: this.isActive(), owners: Array.from(this.activeOwners) };
    this.listeners.forEach(fn => {
      try { fn(state); } catch (e) {}
    });
    document.dispatchEvent(new CustomEvent('clearpath:wakelock', { detail: state }));
  }

  async acquire(owner = 'app') {
    this.activeOwners.add(owner);
    if (!this.isSupported() || document.visibilityState !== 'visible') {
      this.notify();
      return false;
    }
    if (this.isActive()) {
      this.notify();
      return true;
    }
    try {
      this.sentinel = await navigator.wakeLock.request('screen');
      this.sentinel.addEventListener('release', () => {
        this.sentinel = null;
        this.notify();
      });
      this.notify();
      return true;
    } catch (e) {
      this.notify();
      return false;
    }
  }

  async release(owner = null) {
    if (owner) {
      this.activeOwners.delete(owner);
    } else {
      this.activeOwners.clear();
    }
    if (this.activeOwners.size === 0 && this.sentinel) {
      try {
        await this.sentinel.release();
      } catch (e) {}
      this.sentinel = null;
    }
    this.notify();
  }
}

window.ambulanceSiren = new SirenSynthesizer();
window.clearPathVoice = new VoiceAlertManager();
window.ClearPathWakeLock = new WakeLockManager();

// Unlock Web Audio API & warm up SpeechSynthesis voices on first user interaction
['pointerdown', 'touchstart', 'keydown'].forEach((evt) => {
  document.addEventListener(evt, () => {
    if (window.ambulanceSiren && !window.ambulanceSiren.isPlaying) {
      window.ambulanceSiren.init();
    }
    if (window.clearPathVoice) {
      window.clearPathVoice.warmUp();
    }
  }, { passive: true, once: true });
});

window.speakCivilianAmbulanceAlert = function(fromDir, metres, roadName) {
  if (!window.clearPathVoice) return;
  const lang = window.clearPathVoice.getLanguage();
  let msg;

  if (lang === 'ta') {
    const dirMapTa = {
      north: 'வடக்கிலிருந்து',
      south: 'தெற்கிலிருந்து',
      east: 'கிழக்கிலிருந்து',
      west: 'மேற்கிலிருந்து',
      northeast: 'வடகிழக்கிலிருந்து',
      northwest: 'வடமேற்கிலிருந்து',
      southeast: 'தென்கிழக்கிலிருந்து',
      southwest: 'தென்மேற்கிலிருந்து'
    };
    const key = fromDir ? String(fromDir).trim().toLowerCase() : '';
    const dirTa = dirMapTa[key] || 'அருகில்';
    const distTa = metres >= 1000
      ? `${(metres / 1000).toFixed(1)} கிலோமீட்டர்`
      : `${Math.max(10, Math.round(metres))} மீட்டர்`;
    const roadTa = roadName ? ` ${roadName} வழியாக` : '';
    msg = metres <= 1000
      ? `அவசர ஆம்புலன்ஸ் ${distTa} தொலைவில் ${dirTa}${roadTa} வருகிறது. இடதுபுறம் ஒதுங்கி பாதுகாப்பாக வழி விடுங்கள்.`
      : `ஆம்புலன்ஸ் ${dirTa} ${distTa} தொலைவில்${roadTa} நெருங்குகிறது. வழி விடத் தயாராக இருங்கள்.`;
  } else {
    const distText = metres >= 1000
      ? `${(metres / 1000).toFixed(1)} kilometres`
      : `${Math.max(10, Math.round(metres))} metres`;
    const dirPhrase = fromDir ? `from the ${String(fromDir).toLowerCase()}` : 'nearby';
    const roadPhrase = roadName ? ` along ${roadName}` : '';
    msg = metres <= 1000
      ? `Emergency ambulance ${distText} away, approaching ${dirPhrase}${roadPhrase}. Move left and give way safely.`
      : `Ambulance approaching ${dirPhrase}, ${distText} away${roadPhrase}. Prepare to give way.`;
  }

  if (window.clearPathVoice.isActive) {
    window.clearPathVoice.updateMessage(msg);
  } else {
    window.clearPathVoice.startLoop(msg);
  }
};

window.speakPoliceAmbulanceAlert = function(roadName, distKm, compassDir) {
  if (!window.clearPathVoice) return;
  const distText = distKm < 1
    ? `${Math.max(10, Math.round(distKm * 1000))} metres`
    : `${Number(distKm).toFixed(1)} kilometres`;
  const road = roadName || 'your corridor';
  const dir = compassDir || 'ahead';
  const msg = `Priority ambulance alert on ${road}, ${distText} away, travelling ${dir}. Clear the traffic corridor.`;
  window.clearPathVoice.startLoop(msg);
};

// Global utility stop functions accessible everywhere
window.stopAmbulanceAlarm = function() {
  const wasPlaying = window.ambulanceSiren && (window.ambulanceSiren.isPlaying || window.ambulanceSiren.vibrateInterval !== null);
  if (window.ambulanceSiren) {
    window.ambulanceSiren.stop();
  }
  if (window.clearPathVoice) {
    window.clearPathVoice.stop();
  }
  if (wasPlaying && 'vibrate' in navigator) {
    try {
      navigator.vibrate(0);
      navigator.vibrate([]);
    } catch (e) {}
  }
};

window.playSiren = function() {
  if (window.ambulanceSiren) window.ambulanceSiren.start();
};

window.stopSiren = function() {
  window.stopAmbulanceAlarm();
};

/**
 * Calm ascending chime played when an approaching ambulance passes and the corridor clears.
 */
window.playClearChime = function() {
  try {
    if (!window.ambulanceSiren) return;
    window.ambulanceSiren.init();
    const ctx = window.ambulanceSiren.audioCtx;
    if (!ctx) return;

    const notes = [523.25, 659.25, 783.99]; // C5 -> E5 -> G5
    notes.forEach((freq, idx) => {
      const osc = ctx.createOscillator();
      const gain = ctx.createGain();
      const startTime = ctx.currentTime + idx * 0.13;
      const duration = 0.34;

      osc.type = 'sine';
      osc.frequency.setValueAtTime(freq, startTime);

      gain.gain.setValueAtTime(0.001, startTime);
      gain.gain.exponentialRampToValueAtTime(0.18, startTime + 0.03);
      gain.gain.exponentialRampToValueAtTime(0.001, startTime + duration);

      osc.connect(gain);
      gain.connect(ctx.destination);
      osc.start(startTime);
      osc.stop(startTime + duration + 0.02);
    });
  } catch (e) {}
};

window.speakRoadClearMessage = function() {
  if (!window.clearPathVoice || !window.clearPathVoice.isEnabled()) return;
  const lang = window.clearPathVoice.getLanguage();
  const msg = lang === 'ta'
    ? 'பாதை தெளிவாக உள்ளது. வழி விட்டமைக்கு நன்றி.'
    : 'Road clear. Thank you for giving way.';
  window.clearPathVoice.speakOnce(msg, lang);
};

// Guarantee siren/voice stop on exit, and re-acquire Screen Wake Lock when returning to visible tab
window.addEventListener('beforeunload', () => {
  window.stopAmbulanceAlarm();
  if (window.ClearPathWakeLock) window.ClearPathWakeLock.release();
});
window.addEventListener('pagehide', () => window.stopAmbulanceAlarm());
document.addEventListener('visibilitychange', () => {
  if (document.visibilityState === 'hidden' && window.ambulanceSiren && !window.ambulanceSiren.isPlaying) {
    window.stopAmbulanceAlarm();
  } else if (document.visibilityState === 'visible' && window.ClearPathWakeLock && window.ClearPathWakeLock.activeOwners.size > 0) {
    window.ClearPathWakeLock.acquire(Array.from(window.ClearPathWakeLock.activeOwners)[0]);
  }
});
