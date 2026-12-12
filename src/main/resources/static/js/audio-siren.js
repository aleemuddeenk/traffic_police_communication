/**
 * ClearPath Web Audio Emergency Siren Synthesizer
 * Generates an authentic, looping ambulance siren using the Web Audio API
 * and triggers device vibration patterns.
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

    // Cancel device vibration only when siren/vibration was active (avoids console block before gesture)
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

window.ambulanceSiren = new SirenSynthesizer();

// Unlock Web Audio API on first user tap/click so mobile browsers allow async siren alerts
['pointerdown', 'touchstart', 'keydown'].forEach((evt) => {
  document.addEventListener(evt, () => {
    if (window.ambulanceSiren && !window.ambulanceSiren.isPlaying) {
      window.ambulanceSiren.init();
    }
  }, { passive: true, once: true });
});

// Global utility stop functions accessible everywhere
window.stopAmbulanceAlarm = function() {
  const wasPlaying = window.ambulanceSiren && (window.ambulanceSiren.isPlaying || window.ambulanceSiren.vibrateInterval !== null);
  if (window.ambulanceSiren) {
    window.ambulanceSiren.stop();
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

// Guarantee vibration stops when user unloads, switches away, or leaves
window.addEventListener('beforeunload', () => window.stopAmbulanceAlarm());
window.addEventListener('pagehide', () => window.stopAmbulanceAlarm());
document.addEventListener('visibilitychange', () => {
  if (document.visibilityState === 'hidden' && window.ambulanceSiren && !window.ambulanceSiren.isPlaying) {
    window.stopAmbulanceAlarm();
  }
});
