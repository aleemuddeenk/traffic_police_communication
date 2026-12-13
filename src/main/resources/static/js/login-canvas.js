/**
 * ClearPath — Apple Maps Inspired Live Corridor Preview Canvas
 * Smooth dark slate map canvas (#141923) with soft curved route ribbon,
 * subtle System Blue 5 km forward beam, System Green driver pings (#34C759),
 * and glowing System Red ambulance beacon (#FF3B30).
 */
(function () {
  function mountRadarCanvas(canvasId) {
    const canvas = document.getElementById(canvasId);
    if (!canvas || canvas.dataset.cpMounted === '1') return;
    canvas.dataset.cpMounted = '1';

    const ctx = canvas.getContext('2d');
    let W = 0, H = 0;
    const amb = { x: 0, y: 0, t: 0.1, speed: 0.00105 };
    let rings = [];
    let pingTimer = 0;

    const road = [
      { x: 0.10, y: 0.85 },
      { x: 0.34, y: 0.67 },
      { x: 0.55, y: 0.51 },
      { x: 0.77, y: 0.34 },
      { x: 0.93, y: 0.21 }
    ];

    const receivers = [
      { nx: 0.65, ny: 0.43, active: false },
      { nx: 0.78, ny: 0.33, active: false },
      { nx: 0.48, ny: 0.56, active: false },
      { nx: 0.30, ny: 0.35, active: false },
      { nx: 0.72, ny: 0.70, active: false }
    ];

    function resize() {
      W = canvas.width  = canvas.offsetWidth || 480;
      H = canvas.height = canvas.offsetHeight || 360;
    }

    function lerp(a, b, t) { return a + (b - a) * t; }

    function posOnRoad(t) {
      const segments = road.length - 1;
      const seg = Math.min(Math.floor(t * segments), segments - 1);
      const local = (t * segments) - seg;
      const p0 = road[seg];
      const p1 = road[seg + 1];
      return {
        x: lerp(p0.x, p1.x, local) * W,
        y: lerp(p0.y, p1.y, local) * H
      };
    }

    function headingAngle(t) {
      const dt = 0.01;
      const a = posOnRoad(Math.max(0, t - dt));
      const b = posOnRoad(Math.min(1, t + dt));
      return Math.atan2(b.y - a.y, b.x - a.x);
    }

    function addRing() {
      rings.push({ x: amb.x, y: amb.y, r: 10, maxR: Math.min(W, H) * 0.42, opacity: 0.65 });
    }

    function drawMapBackdrop() {
      ctx.save();
      // Subtle map block arteries (clean Apple Maps dark night aesthetic)
      ctx.strokeStyle = 'rgba(255, 255, 255, 0.045)';
      ctx.lineWidth = 1.2;
      [
        [0.05, 0.32, 0.95, 0.44],
        [0.12, 0.56, 0.92, 0.66],
        [0.24, 0.08, 0.38, 0.95],
        [0.62, 0.05, 0.76, 0.94]
      ].forEach(s => {
        ctx.beginPath();
        ctx.moveTo(s[0] * W, s[1] * H);
        ctx.lineTo(s[2] * W, s[3] * H);
        ctx.stroke();
      });

      // Intersecting roads
      ctx.strokeStyle = 'rgba(142, 142, 147, 0.14)';
      ctx.lineWidth = 5;
      ctx.lineCap = 'round';
      [[0.34, 0.67, 0.46, 0.96], [0.55, 0.51, 0.66, 0.88], [0.77, 0.34, 0.50, 0.10]].forEach(s => {
        ctx.beginPath();
        ctx.moveTo(s[0] * W, s[1] * H);
        ctx.lineTo(s[2] * W, s[3] * H);
        ctx.stroke();
      });
      ctx.restore();
    }

    function drawCorridorRoute() {
      ctx.save();
      ctx.lineCap = 'round';
      ctx.lineJoin = 'round';

      // Soft outer route halo
      ctx.strokeStyle = 'rgba(10, 132, 255, 0.22)';
      ctx.lineWidth = 12;
      ctx.beginPath();
      road.forEach((p, i) => {
        if (i === 0) ctx.moveTo(p.x * W, p.y * H);
        else ctx.lineTo(p.x * W, p.y * H);
      });
      ctx.stroke();

      // Core Apple Maps blue route line
      ctx.strokeStyle = 'rgba(10, 132, 255, 0.85)';
      ctx.lineWidth = 4;
      ctx.stroke();
      ctx.restore();
    }

    function drawCone(x, y, angle) {
      const spread = Math.PI / 3; // 60 deg forward cone
      const length = Math.min(W, H) * 0.42;
      ctx.save();
      ctx.beginPath();
      ctx.moveTo(x, y);
      ctx.arc(x, y, length, angle - spread / 2, angle + spread / 2);
      ctx.closePath();

      const grad = ctx.createRadialGradient(x, y, 0, x, y, length);
      grad.addColorStop(0,   'rgba(255, 59, 48, 0.26)');
      grad.addColorStop(0.55, 'rgba(10, 132, 255, 0.12)');
      grad.addColorStop(1,   'rgba(10, 132, 255, 0.0)');
      ctx.fillStyle = grad;
      ctx.fill();

      // Smooth outer arc edge
      ctx.beginPath();
      ctx.arc(x, y, length, angle - spread / 2, angle + spread / 2);
      ctx.strokeStyle = 'rgba(255, 255, 255, 0.18)';
      ctx.lineWidth = 1.2;
      ctx.stroke();
      ctx.restore();
    }

    function drawRings() {
      rings = rings.filter(r => r.opacity > 0.015);
      rings.forEach(r => {
        ctx.beginPath();
        ctx.arc(r.x, r.y, r.r, 0, Math.PI * 2);
        ctx.strokeStyle = `rgba(255, 59, 48, ${r.opacity})`;
        ctx.lineWidth = 1.6;
        ctx.stroke();
        r.r += 2.0;
        r.opacity *= 0.968;
      });
    }

    function drawReceivers(ambX, ambY, angle) {
      receivers.forEach(node => {
        const ox = node.nx * W;
        const oy = node.ny * H;
        const dx = ox - ambX;
        const dy = oy - ambY;
        const dist = Math.hypot(dx, dy);
        const toNode = Math.atan2(dy, dx);
        let diff = toNode - angle;
        while (diff >  Math.PI) diff -= Math.PI * 2;
        while (diff < -Math.PI) diff += Math.PI * 2;
        node.active = (Math.abs(diff) < Math.PI / 3) && (dist < Math.min(W, H) * 0.44);

        ctx.save();
        if (node.active) {
          ctx.beginPath();
          ctx.arc(ox, oy, 13 + Math.sin(Date.now() / 240) * 3, 0, Math.PI * 2);
          ctx.fillStyle = 'rgba(52, 199, 89, 0.22)';
          ctx.fill();
        }

        ctx.beginPath();
        ctx.arc(ox, oy, node.active ? 5.5 : 4, 0, Math.PI * 2);
        ctx.fillStyle = node.active ? '#34C759' : 'rgba(255, 255, 255, 0.28)';
        ctx.fill();

        if (node.active) {
          ctx.strokeStyle = '#FFFFFF';
          ctx.lineWidth = 1.6;
          ctx.stroke();
        }
        ctx.restore();
      });
    }

    function drawAmb(x, y) {
      ctx.save();
      const glow = ctx.createRadialGradient(x, y, 2, x, y, 24);
      glow.addColorStop(0, 'rgba(255, 59, 48, 0.45)');
      glow.addColorStop(1, 'rgba(255, 59, 48, 0)');
      ctx.fillStyle = glow;
      ctx.beginPath();
      ctx.arc(x, y, 24, 0, Math.PI * 2);
      ctx.fill();

      ctx.beginPath();
      ctx.arc(x, y, 9, 0, Math.PI * 2);
      ctx.fillStyle = '#FF3B30';
      ctx.fill();
      ctx.strokeStyle = '#FFFFFF';
      ctx.lineWidth = 2.5;
      ctx.stroke();
      ctx.restore();
    }

    function frame() {
      if (!W || !H) resize();
      ctx.clearRect(0, 0, W, H);

      const bgGrad = ctx.createLinearGradient(0, 0, 0, H);
      bgGrad.addColorStop(0, '#161C28');
      bgGrad.addColorStop(1, '#10141D');
      ctx.fillStyle = bgGrad;
      ctx.fillRect(0, 0, W, H);

      amb.t += amb.speed;
      if (amb.t > 0.88) { amb.t = 0.08; rings = []; }

      const pos = posOnRoad(amb.t);
      amb.x = pos.x;
      amb.y = pos.y;
      const angle = headingAngle(amb.t);

      pingTimer++;
      if (pingTimer % 46 === 0) addRing();

      drawMapBackdrop();
      drawCorridorRoute();
      drawCone(amb.x, amb.y, angle);
      drawRings();
      drawReceivers(amb.x, amb.y, angle);
      drawAmb(amb.x, amb.y);

      requestAnimationFrame(frame);
    }

    window.addEventListener('resize', resize);
    resize();
    addRing();
    requestAnimationFrame(frame);
  }

  function initAllCanvases() {
    mountRadarCanvas('loginMapCanvas');
    mountRadarCanvas('civLoginMapCanvas');
  }

  window.startLoginCanvas = initAllCanvases;
  window.addEventListener('load', initAllCanvases);
})();
