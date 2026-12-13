/**
 * ClearPath — Swiss Editorial Tactical Radar Canvas (Stitch Redesign)
 * Matte charcoal frame (#181917) with crisp vector corridor lines,
 * white 5 km forward-cone sweep, emerald receiver pings (#4EDEA3),
 * and Signal Vermilion ambulance unit (#DA3627).
 */
(function () {
  function mountRadarCanvas(canvasId) {
    const canvas = document.getElementById(canvasId);
    if (!canvas || canvas.dataset.cpMounted === '1') return;
    canvas.dataset.cpMounted = '1';

    const ctx = canvas.getContext('2d');
    let W = 0, H = 0;
    const amb = { x: 0, y: 0, t: 0.08, speed: 0.0011 };
    let rings = [];
    let pingTimer = 0;

    const road = [
      { x: 0.12, y: 0.84 },
      { x: 0.36, y: 0.65 },
      { x: 0.56, y: 0.50 },
      { x: 0.78, y: 0.34 },
      { x: 0.92, y: 0.22 }
    ];

    const receivers = [
      { nx: 0.64, ny: 0.43, active: false, id: 'UNIT-02' },
      { nx: 0.77, ny: 0.32, active: false, id: 'CIV-42' },
      { nx: 0.48, ny: 0.54, active: false, id: 'CIV-19' },
      { nx: 0.31, ny: 0.33, active: false, id: 'OFF-AXIS' },
      { nx: 0.72, ny: 0.70, active: false, id: 'REAR' }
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
      rings.push({ x: amb.x, y: amb.y, r: 8, maxR: Math.min(W, H) * 0.44, opacity: 0.75 });
    }

    function drawGrid() {
      ctx.save();
      // Subtle editorial technical crosshairs
      ctx.strokeStyle = 'rgba(228, 226, 223, 0.08)';
      ctx.lineWidth = 1;
      const step = Math.max(44, Math.min(W, H) / 6);
      for (let x = step / 2; x < W; x += step) {
        ctx.beginPath(); ctx.moveTo(x, 0); ctx.lineTo(x, H); ctx.stroke();
      }
      for (let y = step / 2; y < H; y += step) {
        ctx.beginPath(); ctx.moveTo(0, y); ctx.lineTo(W, y); ctx.stroke();
      }
      ctx.restore();
    }

    function drawRoads() {
      ctx.save();
      // Primary corridor spine
      ctx.strokeStyle = 'rgba(246, 243, 236, 0.34)';
      ctx.lineWidth = 2.5;
      ctx.beginPath();
      road.forEach((p, i) => {
        if (i === 0) ctx.moveTo(p.x * W, p.y * H);
        else ctx.lineTo(p.x * W, p.y * H);
      });
      ctx.stroke();

      // Intersecting arterial lines
      ctx.strokeStyle = 'rgba(246, 243, 236, 0.14)';
      ctx.lineWidth = 1;
      ctx.setLineDash([4, 4]);
      [[0.36, 0.65, 0.45, 0.96], [0.56, 0.50, 0.65, 0.88], [0.78, 0.34, 0.52, 0.12]].forEach(s => {
        ctx.beginPath();
        ctx.moveTo(s[0] * W, s[1] * H);
        ctx.lineTo(s[2] * W, s[3] * H);
        ctx.stroke();
      });
      ctx.restore();
    }

    function drawCone(x, y, angle) {
      const spread = Math.PI / 3; // 60 deg forward cone
      const length = Math.min(W, H) * 0.44;
      ctx.save();
      ctx.beginPath();
      ctx.moveTo(x, y);
      ctx.arc(x, y, length, angle - spread / 2, angle + spread / 2);
      ctx.closePath();

      const grad = ctx.createRadialGradient(x, y, 0, x, y, length);
      grad.addColorStop(0,   'rgba(255, 255, 255, 0.16)');
      grad.addColorStop(0.6, 'rgba(255, 255, 255, 0.06)');
      grad.addColorStop(1,   'rgba(255, 255, 255, 0.0)');
      ctx.fillStyle = grad;
      ctx.fill();

      ctx.strokeStyle = 'rgba(255, 255, 255, 0.45)';
      ctx.lineWidth = 1;
      ctx.beginPath();
      ctx.moveTo(x, y);
      ctx.lineTo(x + Math.cos(angle - spread / 2) * length, y + Math.sin(angle - spread / 2) * length);
      ctx.moveTo(x, y);
      ctx.lineTo(x + Math.cos(angle + spread / 2) * length, y + Math.sin(angle + spread / 2) * length);
      ctx.stroke();

      // Concentric range arcs (1km, 3km, 5km)
      [0.33, 0.66, 1.0].forEach((ratio) => {
        ctx.beginPath();
        ctx.arc(x, y, length * ratio, angle - spread / 2, angle + spread / 2);
        ctx.strokeStyle = ratio === 1.0 ? 'rgba(246,243,236,0.45)' : 'rgba(246,243,236,0.20)';
        ctx.lineWidth = 1;
        ctx.stroke();
      });
      ctx.restore();
    }

    function drawRings() {
      rings = rings.filter(r => r.opacity > 0.015);
      rings.forEach(r => {
        ctx.beginPath();
        ctx.arc(r.x, r.y, r.r, 0, Math.PI * 2);
        ctx.strokeStyle = `rgba(218, 54, 39, ${r.opacity})`;
        ctx.lineWidth = 1.4;
        ctx.stroke();
        r.r += 2.2;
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
        node.active = (Math.abs(diff) < Math.PI / 3) && (dist < Math.min(W, H) * 0.45);

        ctx.save();
        ctx.beginPath();
        ctx.arc(ox, oy, node.active ? 5 : 3.5, 0, Math.PI * 2);
        ctx.fillStyle = node.active ? '#4EDEA3' : 'rgba(199, 198, 195, 0.40)';
        ctx.fill();

        if (node.active) {
          ctx.beginPath();
          ctx.arc(ox, oy, 11 + Math.sin(Date.now() / 220) * 3.5, 0, Math.PI * 2);
          ctx.strokeStyle = 'rgba(78, 222, 163, 0.45)';
          ctx.lineWidth = 1.2;
          ctx.stroke();
        }
        ctx.restore();
      });
    }

    function drawAmb(x, y) {
      ctx.save();
      // Vermilion square beacon (Swiss editorial style)
      ctx.strokeStyle = 'rgba(218, 54, 39, 0.75)';
      ctx.lineWidth = 1.5;
      ctx.strokeRect(x - 13, y - 13, 26, 26);

      ctx.fillStyle = '#DA3627';
      ctx.fillRect(x - 7, y - 7, 14, 14);

      // Crisp white cross inside
      ctx.strokeStyle = '#FFFFFF';
      ctx.lineWidth = 1.8;
      ctx.beginPath();
      ctx.moveTo(x - 3.5, y); ctx.lineTo(x + 3.5, y);
      ctx.moveTo(x, y - 3.5); ctx.lineTo(x, y + 3.5);
      ctx.stroke();
      ctx.restore();
    }

    function draw() {
      if (!ctx) return;
      if (canvas.offsetWidth > 0 && (canvas.width !== canvas.offsetWidth || canvas.height !== canvas.offsetHeight)) {
        resize();
      }
      ctx.clearRect(0, 0, W, H);
      ctx.fillStyle = '#181917';
      ctx.fillRect(0, 0, W, H);

      drawGrid();
      drawRoads();

      amb.t = (amb.t + amb.speed) % 1;
      const pos = posOnRoad(amb.t);
      const angle = headingAngle(amb.t);
      amb.x = pos.x;
      amb.y = pos.y;

      pingTimer++;
      if (pingTimer % 85 === 0) addRing();

      drawCone(amb.x, amb.y, angle);
      drawRings();
      drawReceivers(amb.x, amb.y, angle);
      drawAmb(amb.x, amb.y);

      requestAnimationFrame(draw);
    }

    resize();
    addRing();
    requestAnimationFrame(draw);
    window.addEventListener('resize', resize);
  }

  window.startLoginCanvas = mountRadarCanvas;
  mountRadarCanvas('loginMapCanvas');
})();
