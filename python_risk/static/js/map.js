(() => {
  const DESIGN_W = 1696;
  const DESIGN_H = 1080;

  const NAME_ALIASES = {
    madagascar: "Madagascar",
    madagaskar: "Madagascar",
    kamchatka: "Kamchatka",
    kamichatka: "Kamchatka",
    "northwest territory": "NorthWestTerritory",
    "western united states": "WesternUnitedStates",
    "eastern united states": "EasternUnitedStates",
    "central america": "CentralAmerica",
    "north africa": "NorthAfrica",
    "east africa": "EastAfrica",
    "south africa": "SouthAfrica",
    "great britain": "GreatBritain",
    "western europe": "WesternEurope",
    "northern europe": "NorthernEurope",
    "southern europe": "SouthernEurope",
    "middle east": "MiddleEast",
    "new guinea": "NewGuinea",
    "western australia": "WesternAustralia",
    "eastern australia": "EasternAustralia",
  };

  function keyFromServerName(name) {
    const lower = String(name).toLowerCase();
    if (NAME_ALIASES[lower]) return NAME_ALIASES[lower];
    for (const [k, v] of Object.entries(TerritoryNames)) {
      if (String(v).toLowerCase() === lower || k.toLowerCase() === lower) return k;
    }
    return null;
  }

  class RiskMapView {
    constructor(canvas, onSelect) {
      this.canvas = canvas;
      this.ctx = canvas.getContext("2d");
      this.onSelect = onSelect;
      this.bg = new Image();
      this.bg.src = "/static/assets/map.jpg";
      this.scale = 1;
      this.hoverKey = null;
      this.selectedIds = new Set();
      this.countryByKey = {};
      this.path2d = {};
      this.ownerColors = {};
      this.ready = false;

      for (const [key, d] of Object.entries(TerritoryPathData)) {
        this.path2d[key] = new Path2D(d.path || d);
      }

      this.bg.onload = () => {
        this.ready = true;
        this.resize();
      };

      window.addEventListener("resize", () => this.resize());
      canvas.addEventListener("mousemove", (e) => this._onMove(e));
      canvas.addEventListener("mouseleave", () => {
        this.hoverKey = null;
        this.draw();
      });
      canvas.addEventListener("click", (e) => this._onClick(e));
    }

    resize() {
      const parent = this.canvas.parentElement;
      const w = parent.clientWidth;
      const h = parent.clientHeight;
      this.canvas.width = w * devicePixelRatio;
      this.canvas.height = h * devicePixelRatio;
      this.canvas.style.width = `${w}px`;
      this.canvas.style.height = `${h}px`;
      this.ctx.setTransform(devicePixelRatio, 0, 0, devicePixelRatio, 0, 0);
      this.scale = Math.min(w / DESIGN_W, h / DESIGN_H);
      this.offsetX = (w - DESIGN_W * this.scale) / 2;
      this.offsetY = (h - DESIGN_H * this.scale) / 2;
      this.draw();
    }

    syncState(state) {
      this.countryByKey = {};
      this.ownerColors = {};
      const players = Object.fromEntries((state.players || []).map((p) => [p.id, p]));
      const countries = state.map?.countries || {};
      for (const country of Object.values(countries)) {
        const key = keyFromServerName(country.name);
        if (!key) continue;
        this.countryByKey[key] = country;
        if (country.owner != null && players[country.owner]) {
          this.ownerColors[key] = players[country.owner].color;
        }
      }
      this.draw();
    }

    setSelected(ids) {
      this.selectedIds = new Set(ids || []);
      this.draw();
    }

    _eventPoint(e) {
      const rect = this.canvas.getBoundingClientRect();
      const x = (e.clientX - rect.left - this.offsetX) / this.scale;
      const y = (e.clientY - rect.top - this.offsetY) / this.scale;
      return { x, y };
    }

    _hit(x, y) {
      const ctx = this.ctx;
      ctx.save();
      ctx.setTransform(1, 0, 0, 1, 0, 0);
      let found = null;
      for (const [key, path] of Object.entries(this.path2d)) {
        if (ctx.isPointInPath(path, x, y)) {
          found = key;
          break;
        }
      }
      ctx.restore();
      return found;
    }

    _onMove(e) {
      const { x, y } = this._eventPoint(e);
      const key = this._hit(x, y);
      if (key !== this.hoverKey) {
        this.hoverKey = key;
        this.canvas.style.cursor = key ? "pointer" : "default";
        this.draw();
      }
    }

    _onClick(e) {
      const { x, y } = this._eventPoint(e);
      const key = this._hit(x, y);
      if (!key || !this.countryByKey[key]) return;
      this.onSelect?.(this.countryByKey[key], key);
    }

    draw() {
      if (!this.ready) return;
      const ctx = this.ctx;
      const w = this.canvas.clientWidth;
      const h = this.canvas.clientHeight;
      ctx.clearRect(0, 0, w, h);
      ctx.save();
      ctx.translate(this.offsetX, this.offsetY);
      ctx.scale(this.scale, this.scale);
      ctx.drawImage(this.bg, 0, 0, DESIGN_W, DESIGN_H);

      for (const [key, path] of Object.entries(this.path2d)) {
        const color = this.ownerColors[key] || "rgba(120,140,155,0.25)";
        ctx.fillStyle = color;
        ctx.globalAlpha = this.selectedIds.has(this.countryByKey[key]?.id) ? 0.78 : 0.52;
        if (this.hoverKey === key) ctx.globalAlpha = 0.72;
        ctx.fill(path);
        ctx.globalAlpha = 1;
        ctx.strokeStyle = "rgba(20,32,51,0.35)";
        ctx.lineWidth = 1.2;
        ctx.stroke(path);
      }

      for (const [key, country] of Object.entries(this.countryByKey)) {
        const pt = ArmyPoints[key];
        if (!pt) continue;
        ctx.beginPath();
        ctx.fillStyle = "rgba(255,255,255,0.92)";
        ctx.strokeStyle = "rgba(20,32,51,0.45)";
        ctx.lineWidth = 1.5;
        ctx.arc(pt.x, pt.y, 14, 0, Math.PI * 2);
        ctx.fill();
        ctx.stroke();
        ctx.fillStyle = "#142033";
        ctx.font = "700 13px Manrope, sans-serif";
        ctx.textAlign = "center";
        ctx.textBaseline = "middle";
        ctx.fillText(String(country.troops ?? 0), pt.x, pt.y + 0.5);
      }

      ctx.restore();
    }
  }

  window.RiskMapView = RiskMapView;
})();
