import React, { useState, useEffect, useRef, useMemo, useCallback } from 'react'
import { apiFetch, AUTH_TOKEN } from './api.js'
import * as THREE from 'three'
import { PanelHeader } from './Panels.jsx'
export { WorldPanel, PovPanel }
const BLOCK_COLORS = {
  grass_block:"#4a8a3a", dirt:"#7a5a3c", coarse_dirt:"#6a4a2c", podzol:"#5a4a2c",
  mycelium:"#6a5a6a", stone:"#7a7a7a", granite:"#9a6a5a", diorite:"#c0b8b0",
  andesite:"#8a8a88", deepslate:"#4a4a50", tuff:"#5a5a54", calcite:"#d0ccc0",
  sand:"#d4bc74", red_sand:"#b06a30", sandstone:"#d4c888", red_sandstone:"#b07040",
  gravel:"#7a7878", clay:"#9a9caa", mud:"#5a4a3e", muddy_mangrove_roots:"#4a3828",
  water:"#2850a8", lava:"#cf4a0a", ice:"#8ab8e8", packed_ice:"#7aa8d8", blue_ice:"#5a98d0",
  snow_block:"#e0e0e8", snow:"#e0e0e8", powder_snow:"#eaeaf0",
  oak_log:"#6b5030", birch_log:"#d4c8aa", spruce_log:"#3a2818", dark_oak_log:"#2a1c10",
  jungle_log:"#5a4020", acacia_log:"#6a4030", mangrove_log:"#4a2420", cherry_log:"#3a2020",
  oak_planks:"#b8945f", spruce_planks:"#654321", birch_planks:"#c8b888", dark_oak_planks:"#3a2a18",
  oak_leaves:"#3a8020", birch_leaves:"#6a9a3a", spruce_leaves:"#2a5028", dark_oak_leaves:"#2a6018",
  jungle_leaves:"#308020", acacia_leaves:"#5a8a28", cherry_leaves:"#d898a8", mangrove_leaves:"#3a7030",
  azalea_leaves:"#5a8030", flowering_azalea_leaves:"#6a8848",
  cobblestone:"#6a6a6a", mossy_cobblestone:"#5a7a5a", stone_bricks:"#7a7a76", bricks:"#8a5040",
  coal_ore:"#4a4a4a", iron_ore:"#8a7a6a", copper_ore:"#7a6050", gold_ore:"#7a7050",
  diamond_ore:"#5a7a7a", emerald_ore:"#5a7a5a", lapis_ore:"#3a4a7a", redstone_ore:"#7a3030",
  deepslate_coal_ore:"#3a3a40", deepslate_iron_ore:"#6a5a50", deepslate_copper_ore:"#5a4040",
  deepslate_gold_ore:"#5a5040", deepslate_diamond_ore:"#3a5a5a",
  short_grass:"#4a7a2a", tall_grass:"#4a7a2a", fern:"#3a6a20", large_fern:"#3a6a20",
  seagrass:"#2a6a40", tall_seagrass:"#2a6a40", kelp:"#2a5a30", kelp_plant:"#2a5a30",
  dandelion:"#e0c020", poppy:"#c83020", blue_orchid:"#2090d0", allium:"#a050c0",
  azure_bluet:"#d0d8e0", cornflower:"#4070c0", lily_of_the_valley:"#d0e0d0",
  netherrack:"#6a2828", soul_sand:"#4a3a28", soul_soil:"#3a2a20", basalt:"#4a4a4a",
  blackstone:"#2a2828", crimson_nylium:"#8a1820", warped_nylium:"#1a6a5a",
  glowstone:"#c89a48", nether_bricks:"#2c1010",
  end_stone:"#d8d898", purpur_block:"#9a6a9a",
  bedrock:"#3a3a3a", obsidian:"#1a0a2a", crying_obsidian:"#3a1a4a",
  terracotta:"#9a6040", white_terracotta:"#c8a888", orange_terracotta:"#a06030",
  magenta_terracotta:"#8a4858", light_blue_terracotta:"#6a6878",
  jungle_planks:"#a87856", acacia_planks:"#b3633a", mangrove_planks:"#7a3a3a", cherry_planks:"#e0b8c0",
  bamboo_block:"#9aa84a", bamboo_planks:"#c8b84a", crimson_planks:"#6a3050", warped_planks:"#2a6a64",
  stripped_oak_log:"#b89058", stripped_spruce_log:"#7a5836", stripped_birch_log:"#d8cca0",
  cobbled_deepslate:"#3e3e44", polished_deepslate:"#3a3a40", deepslate_bricks:"#36363c", deepslate_tiles:"#303036",
  smooth_stone:"#9a9a9a", polished_andesite:"#9a9a98", polished_granite:"#a87466", polished_diorite:"#d0c8c0",
  dripstone_block:"#8a6a58", pointed_dripstone:"#8a6a58", amethyst_block:"#9a6ad0", budding_amethyst:"#9a6ad0",
  copper_block:"#c87a52", exposed_copper:"#a88068", weathered_copper:"#6a9a78", oxidized_copper:"#4a9a8a",
  raw_iron_block:"#c4a882", raw_copper_block:"#b06840", raw_gold_block:"#e0c040",
  ancient_debris:"#5a3a30", netherite_block:"#3a3236",
  moss_block:"#5a7a32", moss_carpet:"#5a7a32", grass_path:"#8a7038", dirt_path:"#8a7038", rooted_dirt:"#6a4e36",
  farmland:"#5a3a22", hay_block:"#c8a020", melon:"#4a8a30", pumpkin:"#c87018", carved_pumpkin:"#c87018",
  spore_blossom:"#d06a8a", big_dripleaf:"#4a8a3a", moss:"#5a7a32", mud_bricks:"#6a5040",
  mangrove_roots:"#4a3828", pale_moss_block:"#9aae9a", pale_oak_log:"#d8d4c8", pale_oak_planks:"#cabfa8",
  glass:"#bcd8e0", white_wool:"#e8e8e8", crafting_table:"#9a6a3a", furnace:"#5a5e64", chest:"#8a6a3e",
  bookshelf:"#9a6a3a", barrel:"#9a7848", smoker:"#5a4438", blast_furnace:"#4a4e54", scaffolding:"#c8a850",
  magma_block:"#9a3a14", honey_block:"#e0a020", slime_block:"#6ac060",
  prismarine:"#3a8a7a", sea_lantern:"#c0d8d0", dark_prismarine:"#2a5a4a",
};

const HOSTILE_MOBS = new Set([
  "zombie","skeleton","creeper","spider","cave_spider","enderman","witch","phantom",
  "drowned","pillager","ravager","vex","evoker","vindicator","blaze","ghast",
  "wither_skeleton","magma_cube","slime","hoglin","piglin_brute","warden","stray",
  "husk","silverfish","guardian","elder_guardian","shulker","endermite","breeze","bogged",
]);

function getEntityCategory(type) {
  if (type === "player") return "player";
  if (type === "item") return "item";
  if (HOSTILE_MOBS.has(type)) return "hostile";
  return "passive";
}

const ENTITY_COLORS = {
  hostile: "#ff6b6b",
  passive: "#3ddc97",
  player:  "#5ea2ff",
  item:    "#ffd166",
};

const FAR_SKIP = new Set([
  "short_grass","tall_grass","fern","large_fern","dandelion","poppy","blue_orchid","allium",
  "azure_bluet","red_tulip","orange_tulip","white_tulip","pink_tulip","oxeye_daisy","cornflower",
  "lily_of_the_valley","wither_rose","sunflower","lilac","rose_bush","peony","dead_bush",
  "seagrass","tall_seagrass","sugar_cane","vine","torch","wall_torch","snow",
]);

function makeSkyTexture(stops) {
  const c = document.createElement("canvas");
  c.width = 4;
  c.height = 256;
  const ctx = c.getContext("2d");
  const g = ctx.createLinearGradient(0, 0, 0, 256);
  stops.forEach(([p, col]) => g.addColorStop(p, col));
  ctx.fillStyle = g;
  ctx.fillRect(0, 0, 4, 256);
  const tex = new THREE.CanvasTexture(c);
  tex.colorSpace = THREE.SRGBColorSpace;
  tex.needsUpdate = true;
  return tex;
}

const ATMOS = {
  day:     { stops: [[0,"#1d3e6e"],[0.5,"#122541"],[1,"#0a1220"]],                       fog:"#0f1b2e", sunColor:"#fff1d4", sunPos:[26,44,18],   amb:.95, sun:1.05, hemi:.35, stars:0,   clouds:.55, ff:0   },
  morning: { stops: [[0,"#25456e"],[0.55,"#1a2c48"],[1,"#0c1422"]],                      fog:"#121e30", sunColor:"#ffe2ae", sunPos:[30,30,8],    amb:.85, sun:.95,  hemi:.3,  stars:.08, clouds:.5,  ff:0   },
  sunset:  { stops: [[0,"#131a34"],[0.5,"#3a2344"],[0.78,"#93404a"],[1,"#e08a4e"]],      fog:"#251a2c", sunColor:"#ff9658", sunPos:[34,14,-6],   amb:.68, sun:.85,  hemi:.25, stars:.3,  clouds:.65, ff:.35 },
  sunrise: { stops: [[0,"#141e3a"],[0.5,"#2e2c50"],[0.78,"#a85a52"],[1,"#f0a468"]],      fog:"#221c30", sunColor:"#ffb87e", sunPos:[-30,16,10],  amb:.72, sun:.9,   hemi:.28, stars:.2,  clouds:.6,  ff:.15 },
  night:   { stops: [[0,"#03050c"],[0.55,"#081021"],[1,"#0e1830"]],                      fog:"#070d18", sunColor:"#8aa8d8", sunPos:[-20,36,-26], amb:.42, sun:.5,   hemi:.22, stars:1,   clouds:.22, ff:1   },
};

// targets get interpolated in the animation loop
function applyAtmos(s, timeName, close) {
  const key = ATMOS[timeName] ? timeName : "day";
  const A = ATMOS[key];
  if (!s.skyCache[key]) s.skyCache[key] = makeSkyTexture(A.stops);
  s.scene.background = s.skyCache[key];
  s.scene.fog.density = close ? 0.014 : 0.0055;
  s.env = {
    fog: new THREE.Color(A.fog),
    sunColor: new THREE.Color(A.sunColor),
    sunPos: new THREE.Vector3(A.sunPos[0], A.sunPos[1], A.sunPos[2]),
    amb: A.amb * (close ? 1.15 : 1),
    sun: A.sun * (close ? 1.2 : 1),
    hemi: A.hemi * (close ? 1.5 : 1),
    rim: close ? 0.5 : 0.3,
    stars: A.stars,
    clouds: A.clouds * (close ? 0.5 : 1),
    ff: A.ff,
    lantern: close ? (key === "night" ? 11 : 3.5) : 0,
  };
  s.renderer.setClearColor(A.fog, 1);
}

function makeBlockTexture() {
  const c = document.createElement("canvas");
  c.width = c.height = 32;
  const x = c.getContext("2d");
  x.fillStyle = "#fff";
  x.fillRect(0, 0, 32, 32);
  for (let i = 0; i < 150; i++) {
    const v = 226 + Math.floor(Math.random() * 30);
    x.fillStyle = "rgb(" + v + "," + v + "," + v + ")";
    x.fillRect(Math.floor(Math.random() * 32), Math.floor(Math.random() * 32), 1, 1);
  }
  x.strokeStyle = "rgba(0,0,0,.30)";
  x.lineWidth = 2;
  x.strokeRect(1, 1, 30, 30);
  x.strokeStyle = "rgba(255,255,255,.22)";
  x.lineWidth = 1;
  x.strokeRect(2.5, 2.5, 27, 27);
  const t = new THREE.CanvasTexture(c);
  t.magFilter = THREE.NearestFilter;
  t.colorSpace = THREE.SRGBColorSpace;
  return t;
}

function makeSweepTexture() {
  const c = document.createElement("canvas");
  c.width = c.height = 256;
  const x = c.getContext("2d");
  const g = x.createConicGradient(0, 128, 128);
  g.addColorStop(0, "rgba(255,178,36,0)");
  g.addColorStop(0.86, "rgba(255,178,36,0)");
  g.addColorStop(0.985, "rgba(255,178,36,0.55)");
  g.addColorStop(1, "rgba(255,210,120,0.9)");
  x.fillStyle = g;
  x.beginPath();
  x.arc(128, 128, 127, 0, Math.PI * 2);
  x.fill();
  const t = new THREE.CanvasTexture(c);
  return t;
}

function makeCloudTexture() {
  const c = document.createElement("canvas");
  c.width = 160;
  c.height = 96;
  const x = c.getContext("2d");
  const blob = (bx, by, r, a) => {
    const g = x.createRadialGradient(bx, by, 0, bx, by, r);
    g.addColorStop(0, "rgba(255,255,255," + a + ")");
    g.addColorStop(1, "rgba(255,255,255,0)");
    x.fillStyle = g;
    x.fillRect(bx - r, by - r, r * 2, r * 2);
  };
  blob(55, 52, 40, .5);
  blob(85, 44, 34, .45);
  blob(110, 54, 30, .4);
  blob(70, 60, 26, .35);
  const t = new THREE.CanvasTexture(c);
  return t;
}

function makeTextSprite(text, color) {
  const c = document.createElement("canvas");
  c.width = c.height = 64;
  const x = c.getContext("2d");
  x.font = "700 42px 'Chakra Petch', monospace";
  x.textAlign = "center";
  x.textBaseline = "middle";
  x.shadowColor = "rgba(0,0,0,.8)";
  x.shadowBlur = 6;
  x.fillStyle = color;
  x.fillText(text, 32, 34);
  const tex = new THREE.CanvasTexture(c);
  const sp = new THREE.Sprite(new THREE.SpriteMaterial({ map: tex, transparent: true, opacity: .65, depthTest: false }));
  sp.scale.set(2.6, 2.6, 1);
  sp.renderOrder = 15;
  return sp;
}

function makeGlowTexture() {
  const c = document.createElement("canvas");
  c.width = c.height = 64;
  const ctx = c.getContext("2d");
  const g = ctx.createRadialGradient(32, 32, 0, 32, 32, 32);
  g.addColorStop(0, "rgba(255,255,255,1)");
  g.addColorStop(0.25, "rgba(255,255,255,0.55)");
  g.addColorStop(1, "rgba(255,255,255,0)");
  ctx.fillStyle = g;
  ctx.fillRect(0, 0, 64, 64);
  const tex = new THREE.CanvasTexture(c);
  tex.needsUpdate = true;
  return tex;
}

// limbs pivot at shoulders and hips, in userData for the walk anim
function buildCharacter() {
  const g = new THREE.Group();
  const skin = 0xc8956c, shirt = 0x18a6a6, pants = 0x3a3a86, hair = 0x4a3527, eye = 0x33334d;
  const mk = (w, h, d, color, x, y, z) => {
    const m = new THREE.Mesh(new THREE.BoxGeometry(w, h, d), new THREE.MeshStandardMaterial({ color, roughness: 0.95 }));
    m.position.set(x, y, z);
    return m;
  };
  const limb = (w, h, d, color, x, y, z) => {
    const grp = new THREE.Group();
    grp.position.set(x, y, z);
    grp.add(mk(w, h, d, color, 0, -h / 2, 0));
    return grp;
  };
  const legL = limb(0.2, 0.7, 0.24, pants, -0.12, 0.7, 0);
  const legR = limb(0.2, 0.7, 0.24, pants, 0.12, 0.7, 0);
  const armL = limb(0.18, 0.66, 0.22, shirt, -0.34, 1.4, 0);
  const armR = limb(0.18, 0.66, 0.22, shirt, 0.34, 1.4, 0);
  g.add(legL, legR, armL, armR);
  g.add(mk(0.5, 0.7, 0.26, shirt, 0, 1.05, 0));
  g.add(mk(0.5, 0.5, 0.5, skin, 0, 1.72, 0));
  g.add(mk(0.54, 0.18, 0.54, hair, 0, 1.95, 0));
  g.add(mk(0.54, 0.46, 0.12, hair, 0, 1.74, -0.22));
  g.add(mk(0.1, 0.1, 0.02, eye, -0.12, 1.74, 0.255));
  g.add(mk(0.1, 0.1, 0.02, eye, 0.12, 1.74, 0.255));
  g.userData = { armL, armR, legL, legR };
  return g;
}

function WorldView({ mode, surfaceData, volumeData, entities, trail, orbit, timeName, weather }) {
  const mountRef = useRef(null);
  const sceneRef = useRef(null);
  const [glFailed, setGlFailed] = useState(false);
  const orbitRef = useRef(orbit);
  const modeRef = useRef(mode);
  const timeRef = useRef(timeName);
  const weatherRef = useRef(weather);
  useEffect(() => { orbitRef.current = orbit; }, [orbit]);
  useEffect(() => { modeRef.current = mode; }, [mode]);
  useEffect(() => { timeRef.current = timeName; }, [timeName]);
  useEffect(() => { weatherRef.current = weather; }, [weather]);

  useEffect(() => {
    const s = sceneRef.current;
    if (!s) return;
    applyAtmos(s, timeName, mode === "close");
  }, [timeName, mode]);

  useEffect(() => {
    const s = sceneRef.current;
    if (!s) return;
    s.rainOn = weather === "rain" || weather === "thunder";
    s.thunder = weather === "thunder";
    if (s.rain) s.rain.visible = s.rainOn;
  }, [weather]);

  useEffect(() => {
    const s = sceneRef.current;
    if (!s) return;
    if (s.terrain) {
      s.scene.remove(s.terrain);
      s.terrain.dispose();
      s.terrain = null;
    }
    if (s.waterPlane) {
      s.scene.remove(s.waterPlane);
      s.waterPlane.geometry.dispose();
      s.waterPlane.material.dispose();
      s.waterPlane = null;
    }
    const dummy = new THREE.Object3D();
    const col = new THREE.Color();

    const jitter = (jx, jy, jz) => {
      const f = Math.sin(jx * 127.1 + jy * 269.5 + jz * 311.7) * 43758.5453;
      return 0.93 + (f - Math.floor(f)) * 0.13;
    };
    const setShadowExtent = (ext) => {
      const cam = s.sun.shadow.camera;
      cam.left = -ext;
      cam.right = ext;
      cam.top = ext;
      cam.bottom = -ext;
      cam.near = 1;
      cam.far = 160;
      cam.updateProjectionMatrix();
    };

    if (mode === "close") {
      s.meanY = 0;
      const vd = volumeData;
      if (!vd || !vd.blocks || !vd.blocks.length) return;
      const mesh = new THREE.InstancedMesh(s.cubeGeom, s.standardMat, vd.blocks.length);
      vd.blocks.forEach((b, i) => {
        dummy.position.set(b[0] + 0.5, b[1] + 0.5, b[2] + 0.5);
        dummy.updateMatrix();
        mesh.setMatrixAt(i, dummy.matrix);
        col.set(BLOCK_COLORS[b[3]] || "#6f6f74");
        const j = jitter(b[0], b[1], b[2]);
        col.setRGB(col.r * j, col.g * j, col.b * j);
        mesh.setColorAt(i, col);
      });
      mesh.instanceMatrix.needsUpdate = true;
      if (mesh.instanceColor) mesh.instanceColor.needsUpdate = true;
      mesh.castShadow = true;
      mesh.receiveShadow = true;
      setShadowExtent(16);
      s.scene.add(mesh);
      s.terrain = mesh;
      return;
    }

    const sd = surfaceData;
    if (!sd || !sd.surface || !sd.surface.length) {
      s.meanY = 0;
      return;
    }
    const cols = sd.surface.filter(p => !FAR_SKIP.has(p[3]));
    if (!cols.length) {
      s.meanY = 0;
      return;
    }
    const ys = cols.map(p => p[2]);
    const meanY = ys.reduce((a, b) => a + b, 0) / ys.length;
    s.meanY = meanY;
    const base = Math.floor(Math.min(...ys) - meanY) - 1;
    const maxDepth = 8;
    const tc = new THREE.Color();

    const hmap = new Map();
    for (const p of cols) hmap.set(p[0] + "|" + p[1], p[2]);
    const hAt = (hx, hz, fallback) => {
      const v = hmap.get(hx + "|" + hz);
      return v == null ? fallback : v;
    };
    const L = new THREE.Vector3(0.46, 0.78, 0.31).normalize();
    const N = new THREE.Vector3();

    const insts = [];
    for (const [dx, dz, sy, block] of cols) {
      const topY = sy - meanY;
      const startY = Math.max(base, Math.floor(topY) - maxDepth);
      tc.set(BLOCK_COLORS[block] || "#5a5a5a");
      const slopeX = hAt(dx + 1, dz, sy) - hAt(dx - 1, dz, sy);
      const slopeZ = hAt(dx, dz + 1, sy) - hAt(dx, dz - 1, sy);
      N.set(-slopeX, 2, -slopeZ).normalize();
      const hill = 0.62 + 0.48 * Math.max(0, N.dot(L));
      for (let y = startY; y <= Math.floor(topY); y++) {
        const depth = y >= topY - 0.5 ? 1 : Math.max(0.4, 1 - ((topY - y) / Math.max(1, topY - startY)) * 0.6);
        const j = jitter(dx, y, dz);
        const shade = hill * depth * j;
        insts.push([dx, y, dz, tc.r * shade, tc.g * shade, tc.b * shade]);
      }
    }
    const mesh = new THREE.InstancedMesh(s.cubeGeom, s.lambertMat, insts.length);
    insts.forEach((it, i) => {
      dummy.position.set(it[0] + 0.5, it[1] + 0.5, it[2] + 0.5);
      dummy.updateMatrix();
      mesh.setMatrixAt(i, dummy.matrix);
      col.setRGB(it[3], it[4], it[5]);
      mesh.setColorAt(i, col);
    });
    mesh.instanceMatrix.needsUpdate = true;
    if (mesh.instanceColor) mesh.instanceColor.needsUpdate = true;
    mesh.castShadow = true;
    mesh.receiveShadow = true;
    setShadowExtent(sd.r + 8);
    s.scene.add(mesh);
    s.terrain = mesh;

    if (s.compass) {
      const cr = sd.r + 4;
      s.compass.n.position.set(0, 5, -cr);
      s.compass.s.position.set(0, 5, cr);
      s.compass.e.position.set(cr, 5, 0);
      s.compass.w.position.set(-cr, 5, 0);
    }

    const water = cols.filter(p => p[3] === "water");
    if (water.length > 3) {
      const avgWaterY = water.reduce((sum, p) => sum + p[2], 0) / water.length - meanY;
      const size = sd.r * 2 + 2;
      const wm = new THREE.Mesh(
        new THREE.PlaneGeometry(size, size),
        new THREE.MeshPhongMaterial({ color: 0x2562c8, emissive: 0x06182e, transparent: true, opacity: 0.55, shininess: 140, side: THREE.DoubleSide })
      );
      wm.rotation.x = -Math.PI / 2;
      wm.position.set(0.5, avgWaterY + 0.45, 0.5);
      s.scene.add(wm);
      s.waterPlane = wm;
    }
  }, [mode, surfaceData, volumeData]);

  useEffect(() => {
    const s = sceneRef.current;
    if (!s) return;
    if (s.character) s.character.visible = mode === "close";
    if (s.botGroup) s.botGroup.visible = mode === "far";
  }, [mode, surfaceData, volumeData]);

  useEffect(() => {
    const s = sceneRef.current;
    if (!s) return;
    if (s.entityGroup) {
      s.entityGroup.traverse(c => {
        if (c !== s.entityGroup) {
          c.geometry?.dispose?.();
          c.material?.dispose?.();
        }
      });
      s.scene.remove(s.entityGroup);
      s.entityGroup = null;
    }
    const data = mode === "close" ? volumeData : surfaceData;
    if (!entities || !data) return;
    const yBase = mode === "close" ? data.cy : (s.meanY || 0);
    const lift = mode === "close" ? 0.6 : 1.2;
    const rLim = (data.r || 24) + 2;
    const group = new THREE.Group();
    group.renderOrder = 10;
    for (const e of entities) {
      const ex = Math.round(e.x) - data.cx + 0.5;
      const ez = Math.round(e.z) - data.cz + 0.5;
      if (Math.abs(ex) > rLim || Math.abs(ez) > rLim) continue;
      const ey = Math.round(e.y) - yBase + lift;
      const cat = getEntityCategory(e.type);
      const color = ENTITY_COLORS[cat];
      const mat = new THREE.MeshBasicMaterial({ color, depthTest: false, transparent: true, opacity: 0.95 });
      let geom;
      if (cat === "hostile") geom = new THREE.ConeGeometry(0.45, 1.0, 4);
      else if (cat === "item") geom = new THREE.OctahedronGeometry(0.25, 0);
      else if (cat === "player") geom = new THREE.OctahedronGeometry(0.5, 0);
      else geom = new THREE.SphereGeometry(0.32, 8, 6);
      const mesh = new THREE.Mesh(geom, mat);
      mesh.renderOrder = 11;
      mesh.position.set(ex, ey, ez);
      group.add(mesh);
      if (s.glowTex) {
        const gs = cat === "hostile" ? 2.4 : cat === "player" ? 2.1 : 1.5;
        const glow = new THREE.Sprite(new THREE.SpriteMaterial({
          map: s.glowTex, color, transparent: true, opacity: 0.5,
          depthTest: false, blending: THREE.AdditiveBlending,
        }));
        glow.scale.set(gs, gs, 1);
        glow.position.set(ex, ey, ez);
        glow.renderOrder = 10;
        group.add(glow);
      }
      const ring = new THREE.Mesh(
        new THREE.RingGeometry(0.3, 0.5, 16),
        new THREE.MeshBasicMaterial({ color, transparent: true, opacity: 0.4, side: THREE.DoubleSide, depthTest: false })
      );
      ring.rotation.x = -Math.PI / 2;
      ring.position.set(ex, ey - 0.8, ez);
      ring.renderOrder = 10;
      group.add(ring);
    }
    s.scene.add(group);
    s.entityGroup = group;
  }, [entities, surfaceData, volumeData, mode]);

  useEffect(() => {
    const s = sceneRef.current;
    if (!s) return;
    if (s.trailGroup) {
      s.scene.remove(s.trailGroup);
      s.trailGroup.traverse(c => {
        if (c !== s.trailGroup) {
          c.geometry?.dispose?.();
          c.material?.dispose?.();
        }
      });
    }
    s.trailGroup = null;
    if (mode !== "far") return;
    const sd = surfaceData;
    if (!sd || !trail || trail.length < 2) return;
    const meanY = s.meanY || 0;
    const pts = trail
      .map(p => new THREE.Vector3(p[0] - sd.cx + 0.5, p[1] - meanY + 1.1, p[2] - sd.cz + 0.5))
      .filter(p => Math.abs(p.x) <= sd.r + 2 && Math.abs(p.z) <= sd.r + 2);
    if (pts.length < 2) return;
    const group = new THREE.Group();
    group.renderOrder = 8;
    const curve = new THREE.CatmullRomCurve3(pts);
    const segs = Math.min(160, pts.length * 4);
    const core = new THREE.Mesh(
      new THREE.TubeGeometry(curve, segs, 0.09, 5, false),
      new THREE.MeshBasicMaterial({ color: 0x8ec2ff, transparent: true, opacity: 0.85, depthTest: false })
    );
    core.renderOrder = 9;
    group.add(core);
    const halo = new THREE.Mesh(
      new THREE.TubeGeometry(curve, segs, 0.26, 5, false),
      new THREE.MeshBasicMaterial({ color: 0x5ea2ff, transparent: true, opacity: 0.16, depthTest: false, blending: THREE.AdditiveBlending })
    );
    halo.renderOrder = 8;
    group.add(halo);
    s.scene.add(group);
    s.trailGroup = group;
  }, [trail, surfaceData, mode]);

  useEffect(() => {
    const s = sceneRef.current;
    if (!s) return;
    const close = mode === "close";
    s.camR = close ? 9 : 34;
    s.camRTarget = close ? 9 : 34;
    s.camElev = close ? 5.5 : 22;
    if (s.compassGroup) s.compassGroup.visible = !close;
    if (s.cloudGroup) s.cloudGroup.position.y = close ? 30 : 24;
  }, [mode]);

  useEffect(() => {
    if (typeof THREE === "undefined") return;
    const mount = mountRef.current;
    if (!mount) return;
    const w = mount.clientWidth || 300, h = mount.clientHeight || 200;

    const scene = new THREE.Scene();
    scene.fog = new THREE.FogExp2(0x0d1117, 0.006);

    const camera = new THREE.PerspectiveCamera(42, w / h, 0.1, 500);
    camera.position.set(30, 22, 30);
    camera.lookAt(0, 0, 0);

    let renderer;
    try {
      renderer = new THREE.WebGLRenderer({ antialias: true, alpha: true });
    } catch(e) {
      console.error("WorldView: WebGL unavailable -", e);
      setGlFailed(true);
      return;
    }
    renderer.setPixelRatio(Math.min(window.devicePixelRatio, 2));
    renderer.setSize(w, h);
    renderer.setClearColor(0x0d1117, 1);
    renderer.shadowMap.enabled = true;
    renderer.shadowMap.type = THREE.PCFSoftShadowMap;
    mount.appendChild(renderer.domElement);

    const ambient = new THREE.AmbientLight(0xffffff, 0.9);
    scene.add(ambient);
    const sun = new THREE.DirectionalLight(0xfff3da, 0.9);
    sun.position.set(26, 44, 18);
    sun.castShadow = true;
    sun.shadow.mapSize.set(1024, 1024);
    sun.shadow.bias = -0.0004;
    sun.shadow.normalBias = 0.7;
    scene.add(sun);
    const hemi = new THREE.HemisphereLight(0x9ec8ff, 0x3a2c18, 0.3);
    scene.add(hemi);
    const rim = new THREE.DirectionalLight(0x6fa8ff, 0.3);
    rim.position.set(-26, 16, -22);
    scene.add(rim);
    const lantern = new THREE.PointLight(0xffc878, 0, 14, 2);
    lantern.position.set(0.5, 2.6, 0.5);
    scene.add(lantern);

    const glowTex = makeGlowTexture();
    const blockTex = makeBlockTexture();

    const cubeGeom = new THREE.BoxGeometry(1, 1, 1);
    const lambertMat = new THREE.MeshLambertMaterial({ color: 0xffffff, map: blockTex });
    const standardMat = new THREE.MeshStandardMaterial({ color: 0xffffff, map: blockTex, roughness: 0.85, metalness: 0.02 });

    const botGroup = new THREE.Group();
    botGroup.renderOrder = 20;
    const botGem = new THREE.Mesh(new THREE.OctahedronGeometry(0.6, 0), new THREE.MeshBasicMaterial({ color: 0xffb224, depthTest: false }));
    botGem.renderOrder = 21;
    botGroup.add(botGem);
    const beam = new THREE.Mesh(
      new THREE.CylinderGeometry(0.1, 0.1, 40, 6, 1, true),
      new THREE.MeshBasicMaterial({ color: 0xffb224, transparent: true, opacity: 0.12, depthTest: false })
    );
    beam.position.y = 20;
    beam.renderOrder = 20;
    botGroup.add(beam);
    const ring = new THREE.Mesh(
      new THREE.RingGeometry(0.82, 1.0, 24),
      new THREE.MeshBasicMaterial({ color: 0xffb224, transparent: true, opacity: 0.5, side: THREE.DoubleSide, depthTest: false })
    );
    ring.rotation.x = -Math.PI / 2;
    ring.renderOrder = 20;
    botGroup.add(ring);
    const botGlow = new THREE.Sprite(new THREE.SpriteMaterial({
      map: glowTex, color: 0xffb224, transparent: true, opacity: 0.55,
      depthTest: false, blending: THREE.AdditiveBlending,
    }));
    botGlow.scale.set(3.2, 3.2, 1);
    botGlow.renderOrder = 19;
    botGroup.add(botGlow);
    const botShadow = new THREE.Mesh(
      new THREE.CircleGeometry(0.9, 24),
      new THREE.MeshBasicMaterial({ color: 0x000000, transparent: true, opacity: 0.35, depthWrite: false })
    );
    botShadow.rotation.x = -Math.PI / 2;
    botShadow.position.y = -1.45;
    botShadow.renderOrder = 5;
    botGroup.add(botShadow);
    botGroup.position.set(0.5, 1.5, 0.5);
    scene.add(botGroup);

    const character = buildCharacter();
    character.position.set(0.5, 0, 0.5);
    character.visible = false;
    character.traverse(c => { if (c.isMesh) c.castShadow = true; });
    scene.add(character);

    const sweep = new THREE.Mesh(
      new THREE.CircleGeometry(9, 48),
      new THREE.MeshBasicMaterial({ map: makeSweepTexture(), transparent: true, opacity: 0.5, depthTest: false, blending: THREE.AdditiveBlending, side: THREE.DoubleSide })
    );
    sweep.rotation.x = -Math.PI / 2;
    sweep.position.y = -1.42;
    sweep.renderOrder = 6;
    botGroup.add(sweep);
    [4.5, 9].forEach(rr => {
      const rangeRing = new THREE.Mesh(
        new THREE.RingGeometry(rr - 0.05, rr, 64),
        new THREE.MeshBasicMaterial({ color: 0xffb224, transparent: true, opacity: 0.09, side: THREE.DoubleSide, depthTest: false })
      );
      rangeRing.rotation.x = -Math.PI / 2;
      rangeRing.position.y = -1.42;
      rangeRing.renderOrder = 6;
      botGroup.add(rangeRing);
    });

    const mkStars = (count, size) => {
      const pos = new Float32Array(count * 3);
      for (let i = 0; i < count; i++) {
        const a = Math.random() * Math.PI * 2;
        const elev = Math.acos(Math.random() * 0.85);  // bias to zenith
        const rad = 170 + Math.random() * 40;
        pos[i * 3] = Math.cos(a) * Math.sin(elev) * rad;
        pos[i * 3 + 1] = Math.cos(elev) * rad + 4;
        pos[i * 3 + 2] = Math.sin(a) * Math.sin(elev) * rad;
      }
      const g = new THREE.BufferGeometry();
      g.setAttribute("position", new THREE.BufferAttribute(pos, 3));
      const m = new THREE.Points(g, new THREE.PointsMaterial({
        color: 0xcfe0ff, size, transparent: true, opacity: 0, depthWrite: false, sizeAttenuation: false,
      }));
      m.renderOrder = 1;
      scene.add(m);
      return m;
    };
    const starsA = mkStars(220, 1.6);
    const starsB = mkStars(140, 2.4);

    const cloudGroup = new THREE.Group();
    const cloudTex = makeCloudTexture();
    for (let i = 0; i < 9; i++) {
      const sp = new THREE.Sprite(new THREE.SpriteMaterial({
        map: cloudTex, transparent: true, opacity: 0, depthWrite: false,
      }));
      const sw = 17 + Math.random() * 16;
      sp.scale.set(sw, sw * 0.42, 1);
      sp.position.set((Math.random() - 0.5) * 110, Math.random() * 9, (Math.random() - 0.5) * 110);
      sp.userData = { speed: 0.55 + Math.random() * 0.7, baseOp: 0.4 + Math.random() * 0.45 };
      cloudGroup.add(sp);
    }
    cloudGroup.position.y = 24;
    scene.add(cloudGroup);

    const ffCount = 26;
    const ffBase = new Float32Array(ffCount * 3);
    const ffPhase = new Float32Array(ffCount);
    for (let i = 0; i < ffCount; i++) {
      ffBase[i * 3] = (Math.random() - 0.5) * 26;
      ffBase[i * 3 + 1] = 1.2 + Math.random() * 4;
      ffBase[i * 3 + 2] = (Math.random() - 0.5) * 26;
      ffPhase[i] = Math.random() * Math.PI * 2;
    }
    const ffGeom = new THREE.BufferGeometry();
    ffGeom.setAttribute("position", new THREE.BufferAttribute(ffBase.slice(), 3));
    const fireflies = new THREE.Points(ffGeom, new THREE.PointsMaterial({
      color: 0xc8e87a, size: 0.45, transparent: true, opacity: 0, map: glowTex,
      depthWrite: false, blending: THREE.AdditiveBlending,
    }));
    fireflies.renderOrder = 12;
    scene.add(fireflies);

    const rainCount = 320;
    const rainPos = new Float32Array(rainCount * 3);
    for (let i = 0; i < rainCount; i++) {
      rainPos[i * 3] = (Math.random() - 0.5) * 50;
      rainPos[i * 3 + 1] = Math.random() * 30;
      rainPos[i * 3 + 2] = (Math.random() - 0.5) * 50;
    }
    const rainGeom = new THREE.BufferGeometry();
    rainGeom.setAttribute("position", new THREE.BufferAttribute(rainPos, 3));
    const rain = new THREE.Points(rainGeom, new THREE.PointsMaterial({
      color: 0x9ec8e8, size: 0.32, transparent: true, opacity: 0.42, depthWrite: false,
    }));
    rain.visible = false;
    scene.add(rain);

    // north is -Z in mc
    const compassGroup = new THREE.Group();
    const compass = {
      n: makeTextSprite("N", "#ffb224"),
      e: makeTextSprite("E", "#7287a8"),
      s: makeTextSprite("S", "#7287a8"),
      w: makeTextSprite("W", "#7287a8"),
    };
    compass.n.position.set(0, 5, -28);
    compass.s.position.set(0, 5, 28);
    compass.e.position.set(28, 5, 0);
    compass.w.position.set(-28, 5, 0);
    compassGroup.add(compass.n, compass.e, compass.s, compass.w);
    scene.add(compassGroup);

    const state = {
      scene, camera, renderer, botGroup, ring, cubeGeom,
      lambertMat, standardMat, ambient, sun, hemi, rim, lantern,
      glowTex, botGlow, sweep,
      starsA, starsB, cloudGroup, fireflies, ffBase, ffPhase, rain,
      compass, compassGroup,
      skyCache: {}, env: null,
      rainOn: false, thunder: false, flashLeft: 0, nextFlash: 4,
      character, charArmL: character.userData.armL, charArmR: character.userData.armR,
      charLegL: character.userData.legL, charLegR: character.userData.legR,
      terrain: null, entityGroup: null, trailGroup: null, waterPlane: null,
      raf: 0, angle: 0.7, camR: 34, camElev: 22, camRTarget: 34, meanY: 0,
      dragging: false, dragX: 0,
    };
    sceneRef.current = state;
    applyAtmos(state, timeRef.current, modeRef.current === "close");
    state.rainOn = weatherRef.current === "rain" || weatherRef.current === "thunder";
    state.thunder = weatherRef.current === "thunder";
    rain.visible = state.rainOn;

    const ro = new ResizeObserver(() => {
      const rw = mount.clientWidth, rh = mount.clientHeight;
      if (!rw || !rh) return;
      renderer.setSize(rw, rh);
      camera.aspect = rw / rh;
      camera.updateProjectionMatrix();
    });
    ro.observe(mount);

    const onDown = (e) => {
      state.dragging = true;
      state.dragX = e.clientX;
      mount.style.cursor = "grabbing";
    };
    const onMove = (e) => {
      if (!state.dragging) return;
      state.angle += (e.clientX - state.dragX) * 0.01;
      state.dragX = e.clientX;
    };
    const onUp = () => {
      state.dragging = false;
      mount.style.cursor = "grab";
    };
    mount.addEventListener("mousedown", onDown);
    window.addEventListener("mousemove", onMove);
    window.addEventListener("mouseup", onUp);

    const onWheel = (e) => {
      e.preventDefault();
      const close = modeRef.current === "close";
      const lo = close ? 4 : 14, hi = close ? 18 : 80;
      state.camRTarget = Math.max(lo, Math.min(hi, state.camRTarget + e.deltaY * 0.03));
    };
    mount.addEventListener("wheel", onWheel, { passive: false });

    let t0 = performance.now();
    const animate = () => {
      const st = sceneRef.current;
      if (!st) return;
      st.raf = requestAnimationFrame(animate);
      const t = performance.now();
      const dt = (t - t0) / 1000;
      t0 = t;
      const close = modeRef.current === "close";
      st.camR += (st.camRTarget - st.camR) * Math.min(1, dt * 8);
      const tx = close ? 0.5 : 0, ty = close ? 1.1 : 0, tz = close ? 0.5 : 0;
      if (orbitRef.current && !st.dragging) st.angle += dt * (close ? 0.12 : 0.06);
      const elev = close ? st.camElev : st.camElev * (st.camR / 34);
      st.camera.position.x = tx + Math.cos(st.angle) * st.camR;
      st.camera.position.z = tz + Math.sin(st.angle) * st.camR;
      st.camera.position.y = ty + elev + Math.sin(t * 0.0003) * (close ? 0.3 : 1.4);
      st.camera.lookAt(tx, ty, tz);
      if (st.botGroup.visible) {
        st.botGroup.children[0].rotation.y += dt * 0.4;
        st.ring.scale.setScalar(1 + Math.sin(t * 0.004) * 0.15);
        st.ring.material.opacity = 0.35 + Math.sin(t * 0.004) * 0.2;
        if (st.botGlow) {
          st.botGlow.material.opacity = 0.45 + Math.sin(t * 0.004) * 0.18;
          st.botGlow.scale.setScalar(3.0 + Math.sin(t * 0.004) * 0.4);
        }
      }
      if (st.character.visible) {
        st.character.rotation.y = Math.sin(t * 0.0004) * 0.9;
        st.character.position.y = Math.sin(t * 0.0016) * 0.04;
        const swing = Math.sin(t * 0.0016) * 0.2;
        if (st.charArmL) {
          st.charArmL.rotation.x = swing;
          st.charArmR.rotation.x = -swing;
          st.charLegL.rotation.x = -swing * 0.7;
          st.charLegR.rotation.x = swing * 0.7;
        }
      }
      if (st.waterPlane) st.waterPlane.material.opacity = 0.42 + Math.sin(t * 0.0008) * 0.1;

      if (st.env) {
        const k = Math.min(1, dt * 1.6);
        st.ambient.intensity += (st.env.amb - st.ambient.intensity) * k;
        st.sun.intensity += (st.env.sun - st.sun.intensity) * k;
        st.hemi.intensity += (st.env.hemi - st.hemi.intensity) * k;
        st.rim.intensity += (st.env.rim - st.rim.intensity) * k;
        st.lantern.intensity += (st.env.lantern - st.lantern.intensity) * k;
        st.sun.color.lerp(st.env.sunColor, k);
        st.sun.position.lerp(st.env.sunPos, k);
        if (st.scene.fog) st.scene.fog.color.lerp(st.env.fog, k);

        const tw = 0.75 + 0.25 * Math.sin(t * 0.0014);
        st.starsA.material.opacity += (st.env.stars * tw - st.starsA.material.opacity) * k;
        st.starsB.material.opacity += (st.env.stars * (1.5 - tw) * 0.8 - st.starsB.material.opacity) * k;

        st.cloudOp = (st.cloudOp || 0) + (st.env.clouds - (st.cloudOp || 0)) * k;
        for (const sp of st.cloudGroup.children) {
          sp.position.x += sp.userData.speed * dt;
          if (sp.position.x > 62) sp.position.x = -62;
          sp.material.opacity = sp.userData.baseOp * st.cloudOp;
        }

        st.fireflies.material.opacity += (st.env.ff * 0.85 - st.fireflies.material.opacity) * k;
        if (st.fireflies.material.opacity > 0.02) {
          const fp = st.fireflies.geometry.attributes.position;
          for (let i = 0; i < fp.count; i++) {
            const ph = st.ffPhase[i];
            fp.array[i * 3]     = st.ffBase[i * 3]     + Math.sin(t * 0.00042 + ph) * 2.2;
            fp.array[i * 3 + 1] = st.ffBase[i * 3 + 1] + Math.sin(t * 0.00077 + ph * 2) * 0.9;
            fp.array[i * 3 + 2] = st.ffBase[i * 3 + 2] + Math.cos(t * 0.00051 + ph) * 2.2;
          }
          fp.needsUpdate = true;
        }
      }

      if (st.rainOn && st.rain.visible) {
        const rp = st.rain.geometry.attributes.position;
        for (let i = 0; i < rp.count; i++) {
          rp.array[i * 3 + 1] -= 21 * dt;
          if (rp.array[i * 3 + 1] < -2) {
            rp.array[i * 3 + 1] = 26 + Math.random() * 6;
            rp.array[i * 3] = (Math.random() - 0.5) * 50;
            rp.array[i * 3 + 2] = (Math.random() - 0.5) * 50;
          }
        }
        rp.needsUpdate = true;
        if (st.thunder) {
          st.nextFlash -= dt;
          if (st.nextFlash <= 0) {
            st.flashLeft = 0.16;
            st.nextFlash = 5 + Math.random() * 9;
          }
        }
      }
      if (st.flashLeft > 0) {
        st.flashLeft -= dt;
        st.ambient.intensity += 1.7 * Math.max(0, st.flashLeft) / 0.16;
      }

      if (st.sweep && st.botGroup.visible) st.sweep.rotation.z += dt * 1.1;

      st.renderer.render(st.scene, st.camera);
    };
    animate();

    return () => {
      cancelAnimationFrame(state.raf);
      ro.disconnect();
      mount.removeEventListener("mousedown", onDown);
      window.removeEventListener("mousemove", onMove);
      window.removeEventListener("mouseup", onUp);
      mount.removeEventListener("wheel", onWheel);
      renderer.dispose();
      if (mount.contains(renderer.domElement)) mount.removeChild(renderer.domElement);
      sceneRef.current = null;
    };
  }, []);

  if (glFailed) {
    return (
      <div style={{position:"absolute", inset:0, display:"flex", flexDirection:"column", alignItems:"center", justifyContent:"center", gap:8, color:"var(--fg-3)"}}>
        <span style={{fontSize:18, opacity:.6}}>▦</span>
        <span className="disp upper" style={{fontSize:9, letterSpacing:".24em"}}>3D view unavailable</span>
        <span style={{fontSize:9.5}}>WebGL could not start in this browser</span>
      </div>
    );
  }
  return <div ref={mountRef} style={{position:"absolute", inset:0, cursor:"grab"}} />;
}

function HudCorner({ pos }) {
  const [v, h] = pos.split("-");
  const style = { [v]: 5, [h]: 5 };
  const flipX = h === "right" ? -1 : 1;
  const flipY = v === "bottom" ? -1 : 1;
  return (
    <div className="hudcorner" style={style}>
      <svg width="14" height="14" viewBox="0 0 14 14" style={{transform:`scale(${flipX},${flipY})`}}>
        <path d="M1 9 L1 1 L9 1" fill="none" stroke="#ffb22488" strokeWidth="1.6"/>
      </svg>
    </div>
  );
}

const MAP_RANGES = [16, 24, 32, 48];

function WorldPanel({ status, trail, surfaceData, volumeData, entities, mode, setMode, orbit, setOrbit, mapRange, setMapRange }) {
  const entCounts = useMemo(() => {
    if (!entities) return { hostile: 0, passive: 0, other: 0 };
    let hostile = 0, passive = 0, other = 0;
    for (const e of entities) {
      const cat = getEntityCategory(e.type);
      if (cat === "hostile") hostile++;
      else if (cat === "passive") passive++;
      else other++;
    }
    return { hostile, passive, other };
  }, [entities]);

  const close = mode === "close";

  return (
    <div className="pnl col rise" style={{flex:"1 1 0", minHeight:200, position:"relative", animationDelay:".12s"}}>
      <PanelHeader title="World" accent="var(--sys)" right={
        <div style={{display:"flex", gap:6, alignItems:"center"}}>
          <div className="seg">
            <button className={!close ? "on" : ""} onClick={() => setMode("far")}>FAR</button>
            <button className={close ? "on" : ""} onClick={() => setMode("close")}>CLOSE</button>
          </div>
          <button className="btn mini ghost" onClick={() => setOrbit(!orbit)}
            style={orbit ? {color:"var(--task)", borderColor:"#ffb22455"} : null}>
            {orbit ? "● orbit" : "○ manual"}
          </button>
        </div>
      } />
      <div style={{flex:1, position:"relative", background: close ? "#0e1622" : "#0b1018", overflow:"hidden"}}>
        <WorldView mode={mode} surfaceData={surfaceData} volumeData={volumeData} entities={entities} trail={trail} orbit={orbit}
          timeName={status.time} weather={status.weather} />
        <div style={{position:"absolute", inset:0, pointerEvents:"none", zIndex:1,
          background:"radial-gradient(125% 95% at 50% 32%, transparent 52%, rgba(2,4,8,.55) 100%)",
          boxShadow:"inset 0 0 50px 6px rgba(0,0,0,.45)"}}></div>
        <div style={{position:"absolute", inset:0, pointerEvents:"none", zIndex:1, opacity:.5,
          background:"repeating-linear-gradient(to bottom, transparent 0 2px, rgba(0,0,0,.09) 2px 3px)"}}></div>
        <HudCorner pos="top-left" /><HudCorner pos="top-right" />
        <HudCorner pos="bottom-left" /><HudCorner pos="bottom-right" />
        <div style={{position:"absolute", top:6, left:22, fontSize:9, color:"var(--fg-2)", letterSpacing:".08em", pointerEvents:"none", zIndex:2}}>
          <span style={{color:"var(--task)"}}>◆</span> {status.pos.join(", ")}
          <span style={{color:"var(--fg-3)", marginLeft:6}}>{close ? "close-up" : "overview"}</span>
        </div>
        <div style={{position:"absolute", top:6, right:22, fontSize:9, pointerEvents:"none", display:"flex", gap:7, zIndex:2}}>
          {entCounts.hostile > 0 && <span style={{color:"var(--red)", textShadow:"0 0 6px #ff6b6b66"}}>▲ {entCounts.hostile}</span>}
          {entCounts.passive > 0 && <span style={{color:"var(--rp)"}}>● {entCounts.passive}</span>}
        </div>
        <div style={{position:"absolute", bottom:42, left:14, fontSize:10, pointerEvents:"none", display:"flex", gap:8, color:"var(--fg-3)", zIndex:2}}>
          <span><span style={{color:"#ff6b6b"}}>▲</span> hostile</span>
          <span><span style={{color:"#3ddc97"}}>●</span> passive</span>
          <span><span style={{color:"#ffd166"}}>◆</span> item</span>
          <span><span style={{color:"#5ea2ff"}}>●</span> player</span>
        </div>
        {close ? (
          <div style={{position:"absolute", bottom:6, right:22, fontSize:8, color:"var(--fg-3)", letterSpacing:".06em", pointerEvents:"none", zIndex:2}}>
            drag to rotate, scroll to zoom
          </div>
        ) : (
          <div style={{position:"absolute", bottom:5, right:22, fontSize:9, display:"flex", gap:4, alignItems:"center", zIndex:2}}>
            <span style={{color:"var(--fg-3)", letterSpacing:".08em", pointerEvents:"none"}}>R</span>
            <div className="seg" style={{background:"#070a10cc"}}>
              {MAP_RANGES.map(r => (
                <button key={r} className={mapRange === r ? "on" : ""} onClick={() => setMapRange(r)}>{r}</button>
              ))}
            </div>
          </div>
        )}
      </div>
    </div>
  );
}

const POV_RATES = [
  { label: "OFF", ms: 0 },
  { label: "1s", ms: 1000 },
  { label: "3s", ms: 3000 },
  { label: "10s", ms: 10000 },
];
const POV_RES = ["360p", "480p", "720p"];
const POV_MODES = ["eco", "standard", "heavy"];

// visionSeq goes up on sse vision_frame so cached frames refresh even with polling off
function PovPanel({ visionSeq }) {
  const [cadence, setCadence] = useState(0);
  const [imgSrc, setImgSrc] = useState(null);
  const [failed, setFailed] = useState(false);
  const [vstatus, setVstatus] = useState(null);
  const bustRef = useRef(0);

  const fetchStatus = useCallback(() => {
    apiFetch("/api/vision/status").then(r => r.json()).then(setVstatus).catch(() => {});
  }, []);

  // preload with an offscreen Image to avoid flicker, token in query since <img> can't send headers
  const loadFrame = useCallback((maxAgeMs) => {
    const url = "/api/vision/frame?maxAgeMs=" + maxAgeMs + "&_=" + (++bustRef.current)
      + (AUTH_TOKEN ? "&token=" + encodeURIComponent(AUTH_TOKEN) : "");
    const im = new Image();
    im.onload = () => {
      setImgSrc(url);
      setFailed(false);
    };
    im.onerror = () => setFailed(true);
    im.src = url;
  }, []);

  useEffect(() => {
    loadFrame(2500);
    fetchStatus();
  }, [loadFrame, fetchStatus]);
  useEffect(() => { if (visionSeq > 0) loadFrame(2500); }, [visionSeq, loadFrame]);
  useEffect(() => {
    if (!cadence) return;
    const id = setInterval(() => loadFrame(2500), cadence);
    return () => clearInterval(id);
  }, [cadence, loadFrame]);
  useEffect(() => {
    const id = setInterval(fetchStatus, 30000);
    return () => clearInterval(id);
  }, [fetchStatus]);

  const snap = () => {
    loadFrame(0);
    fetchStatus();
  };

  const setVision = async (patch) => {
    try {
      const r = await apiFetch("/api/vision/config", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(patch),
      }).then(r => r.json());
      setVstatus(r);
      loadFrame(0);
    } catch(e) {}
  };

  const emptyMsg = vstatus && vstatus.enabled === false
    ? "vision off - enable vision.enabled in mindcraft.json"
    : "no frame yet";

  return (
    <div className="pnl col rise" style={{flexShrink:0, animationDelay:".16s"}}>
      <PanelHeader title="POV" accent="var(--violet)" right={
        <div style={{display:"flex", gap:6, alignItems:"center"}}>
          <div className="seg">
            {POV_RATES.map(r => (
              <button key={r.ms} className={cadence === r.ms ? "on" : ""} onClick={() => setCadence(r.ms)}>{r.label}</button>
            ))}
          </div>
          <button className="btn mini ghost" onClick={snap} title="force a fresh render right now">SNAP</button>
        </div>
      } />
      <div style={{position:"relative", width:"100%", aspectRatio:"16/9", background:"#05080e", overflow:"hidden"}}>
        {imgSrc && !failed && (
          <img src={imgSrc} alt="" draggable={false}
            style={{position:"absolute", inset:0, width:"100%", height:"100%", objectFit:"cover", display:"block"}} />
        )}
        {failed && (
          <div style={{position:"absolute", inset:10, display:"flex", alignItems:"center", justifyContent:"center",
            border:"1px dashed var(--line)", borderRadius:4, fontSize:10.5, color:"var(--fg-3)", textAlign:"center", padding:"0 14px"}}>
            {emptyMsg}
          </div>
        )}
      </div>
      <div style={{display:"flex", alignItems:"center", flexWrap:"wrap", gap:8, padding:"9px", fontSize:11}}>
        <span className="dim" style={{minWidth:0, overflow:"hidden", textOverflow:"ellipsis", whiteSpace:"nowrap", letterSpacing:".06em", fontVariantNumeric:"tabular-nums"}}>
          {vstatus
            ? (vstatus.resolution || "-") + " | " + (vstatus.activeSource || vstatus.source || "-") +
              (vstatus.renderMode && (vstatus.activeSource || vstatus.source) !== "screenshot" ? " " + vstatus.renderMode : "") + " | "
              + (vstatus.lastRenderMs ? vstatus.lastRenderMs + "ms" : "-")
            : "-"}
        </span>
        <div style={{flex:1}}></div>
        <div className="seg" style={{flexShrink:0}} title="raycast render mode: eco = colors and entity boxes, standard = entity shapes, heavy = textures and animations">
          {POV_MODES.map(m => (
            <button key={m} className={vstatus && vstatus.renderMode === m ? "on" : ""} onClick={() => setVision({ renderMode: m })}>{m}</button>
          ))}
        </div>
        <div className="seg" style={{flexShrink:0}}>
          {POV_RES.map(r => (
            <button key={r} className={vstatus && vstatus.resolution === r ? "on" : ""} onClick={() => setVision({ resolution: r })}>{r}</button>
          ))}
        </div>
      </div>
    </div>
  );
}
