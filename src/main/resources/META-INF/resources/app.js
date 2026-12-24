// The page: storms as glowing clouds above a night map. The forecast comes from the server; nothing is invented here.
const $ = id => document.getElementById(id), W = 1750, H = 875, SIDE = 128, DOTS = SIDE * SIDE, PAST = 4, NEXT = 6, COUNT = 8, ACROSS = (W >> 4) + 1, DOWN = (H >> 4) + 1, NARROW = .79;
const RAIN = 50; // half a millimetre an hour, as the server packs it
const canvas = $('sky'), gl = canvas.getContext('webgl2', {antialias: true, powerPreference: 'high-performance'});
if (!gl || !gl.getExtension('EXT_color_buffer_float')) { $('says').textContent = 'This page needs WebGL 2.'; throw new Error('no WebGL 2'); }

const FIELD = `
uniform highp sampler2DArray sky, futures; uniform highp sampler2D flow; uniform float at; uniform int look, known; uniform vec2 box;
vec2 way(vec2 p) { return texture(flow, (p / 16. + .5) / vec2(${ACROSS}., ${DOWN}.)).xy; }
vec4 spline(float v) { vec4 n = vec4(1., 2., 3., 4.) - v, s = n * n * n; float x = s.x, y = s.y - 4. * s.x, z = s.z - 4. * s.y + 6. * s.x; return vec4(x, y, z, 6. - x - y - z) / 6.; }
float smoothly(highp sampler2DArray t, vec2 p, vec2 size, float layer) { // a smooth surface through the squares, with four looks
  p -= .5; vec2 f = fract(p); p -= f; vec4 a = spline(f.x), b = spline(f.y); vec4 c = p.xxyy + vec2(-.5, 1.5).xyxy, s = vec4(a.xz + a.yw, b.xz + b.yw), o = (c + vec4(a.yw, b.yw) / s) / size.xxyy;
  float sx = s.x / (s.x + s.y), sy = s.z / (s.z + s.w);
  return mix(mix(texture(t, vec3(o.yw, layer)).r, texture(t, vec3(o.xw, layer)).r, sx), mix(texture(t, vec3(o.yz, layer)).r, texture(t, vec3(o.xz, layer)).r, sx), sy); }
float seen(vec2 p, float layer) { return smoothly(sky, p, vec2(${W}., ${H}.), layer); }
float past(vec2 p, float t) { float k = min(floor(t), float(known) - 2.), f = t - k; vec2 w = way(p); return mix(seen(p - w * f, k), seen(p + w * (1. - f), k + 1.), f); }
float future(vec2 p, int i, float t) { float k = min(floor(t), 5.), f = t - k; vec2 w = way(p), q = p - box;
  float a = k < .5 ? seen(p - w * f, 3.) : smoothly(futures, q - w * f, vec2(${SIDE}.), float(i * ${NEXT}) + k - 1.), b = smoothly(futures, q + w * (1. - f), vec2(${SIDE}.), float(i * ${NEXT}) + k); return mix(a, b, f); }
float rain(vec2 p) {
  if (at <= 3.) return past(p, at);
  if (look == 9) return past(p, at);
  if (look == 8) { float s = 0.; for (int i = 0; i < ${COUNT}; i++) s += smoothstep(.14, .24, future(p, i, at - 3.)); return s / 8.; }
  return future(p, look, at - 3.); }`;
const PAINT = `
vec3 paint(float v) { // from a drizzle to a downpour
  vec3 c = mix(vec3(.03, .16, .34), vec3(.05, .50, .74), smoothstep(.04, .2, v)); c = mix(c, vec3(.30, .93, .92), smoothstep(.18, .34, v)); c = mix(c, vec3(1., .86, .36), smoothstep(.38, .52, v)); c = mix(c, vec3(1., .42, .16), smoothstep(.52, .62, v)); return mix(c, vec3(1., .18, .62), smoothstep(.62, .76, v)); }
vec3 hope(float v) { vec3 c = mix(vec3(.10, .10, .42), vec3(.45, .22, 1.), smoothstep(0., .4, v)); c = mix(c, vec3(1., .33, .80), smoothstep(.35, .75, v)); return mix(c, vec3(1., .90, .78), smoothstep(.75, 1., v)); }`;
const QUAD = `out vec2 uv; void main() { uv = vec2(gl_VertexID & 1, gl_VertexID >> 1) * 2.; gl_Position = vec4(uv * 2. - 1., 0., 1.); }`;
const WORLD = `uniform mat4 view; uniform vec3 eye; vec3 world(vec2 p, float up) { return vec3((p.x - ${(W / 2).toFixed(1)}) * ${NARROW}, up, p.y - ${(H / 2).toFixed(1)}); }`;
const program = (vertex, fragment) => {
  const p = gl.createProgram();
  for (const [type, code] of [[gl.VERTEX_SHADER, vertex], [gl.FRAGMENT_SHADER, fragment]]) { const s = gl.createShader(type); gl.shaderSource(s, '#version 300 es\nprecision highp float; precision highp int;\n' + code); gl.compileShader(s); if (!gl.getShaderParameter(s, gl.COMPILE_STATUS)) throw new Error(gl.getShaderInfoLog(s)); gl.attachShader(p, s); }
  gl.linkProgram(p); if (!gl.getProgramParameter(p, gl.LINK_STATUS)) throw new Error(gl.getProgramInfoLog(p));
  const at = {}; for (let i = 0, n = gl.getProgramParameter(p, gl.ACTIVE_UNIFORMS); i < n; i++) { const u = gl.getActiveUniform(p, i); at[u.name] = gl.getUniformLocation(p, u.name); } return {p, at}; };

const country = program(QUAD, FIELD + `in vec2 uv; out vec4 o; void main() { vec2 p = uv * vec2(${W}., ${H}.); float v;
  if (at <= 3. || look == 9) { float k = min(floor(at), float(known) - 2.), f = at - k; vec2 w = way(p), s = vec2(${W}., ${H}.); v = mix(texture(sky, vec3((p - w * f) / s, k)).r, texture(sky, vec3((p + w * (1. - f)) / s, k + 1.)).r, f); }
  else v = texture(sky, vec3((p - way(p) * (at - 3.)) / vec2(${W}., ${H}.), 3.)).r; o = vec4(v, 0., 0., 1.); }`);
const region = program(QUAD, FIELD + `in vec2 uv; out vec4 o; void main() { o = vec4(rain(box + uv * ${SIDE}.), 0., 0., 1.); }`);
const LOOK = `uniform sampler2D wide, near; uniform vec2 box; uniform float dim, chance;
  float inside(vec2 p) { vec2 q = (p - box) / ${SIDE}.; return step(0., min(min(q.x, q.y), min(1. - q.x, 1. - q.y))); }
  float field(vec2 p) { return inside(p) > .5 ? texture(near, (p - box) / ${SIDE}.).r : texture(wide, p / vec2(${W}., ${H}.)).r * dim * step(0., min(min(p.x, p.y), min(${W}. - p.x, ${H}. - p.y))); }`;
const ground = program(WORLD + `out vec2 p; void main() { p = mix(vec2(-420., -300.), vec2(${W + 420}., ${H + 300}.), vec2(gl_VertexID & 1, gl_VertexID >> 1)); gl_Position = view * vec4(world(p, 0.), 1.); }`,
  LOOK + PAINT + `uniform sampler2D map; uniform float far; in vec2 p; out vec4 o; void main() {
  vec2 q = (p + 60.) / vec2(${W + 120}., ${H + 120}.); vec2 e = smoothstep(0., .05, q) * smoothstep(0., .05, 1. - q); vec3 c = mix(vec3(.010, .019, .032), texture(map, q).rgb, e.x * e.y);
  float wet = inside(p) > .5 ? textureLod(near, (p - box) / ${SIDE}., 3.).r : textureLod(wide, p / vec2(${W}., ${H}.), 1.).r * dim; c += (chance > .5 && inside(p) > .5 ? hope(wet) : paint(wet)) * smoothstep(.02, .5, wet) * .33;
  vec2 r = abs((p - box) / ${SIDE}. - .5); float edge = max(r.x, r.y) - .5, line = exp(-abs(edge) * ${SIDE}. * 9. / (1. + far * .018)); c += vec3(.22, .84, .93) * (line * .9 + exp(-max(edge, 0.) * 26.) * step(0., edge) * .09); if (edge > 0.) c *= mix(1., .62, 1. - dim * .4); o = vec4(c, 1.); }`);
const line = program(WORLD + `in vec2 a; void main() { gl_Position = view * vec4(world(a, .02), 1.); }`, `uniform vec4 tint; out vec4 o; void main() { o = tint; }`);
const cloud = program(QUAD, WORLD + LOOK + PAINT + `uniform mat4 back; uniform float tall, frame, seconds; in vec2 uv; out vec4 o;
  float hash(vec2 p) { return fract(sin(dot(p, vec2(127.1, 311.7))) * 43758.5453); } float noise(vec2 p) { vec2 i = floor(p), f = fract(p); f = f * f * (3. - 2. * f); return mix(mix(hash(i), hash(i + vec2(1, 0)), f.x), mix(hash(i + vec2(0, 1)), hash(i + 1.), f.x), f.y); }
  float top(float v) { return tall * (.10 + 1.25 * v * v) * smoothstep(.03, .12, v); }
  void main() {
    vec4 q = back * vec4(uv * 2. - 1., 1., 1.); vec3 d = normalize(q.xyz / q.w - eye); if (d.y > -.02) discard; float most = tall * .95, a = max(0., (most - eye.y) / d.y), b = -eye.y / d.y; vec3 s = d * (b - a) / 72.; vec3 p = eye + d * a;
    p += s * fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(.06711056, .00583715))) + frame * .618); float light = 1.; vec3 sum = vec3(0.); float each = length(s) / tall;
    for (int i = 0; i < 72; i++, p += s) {
      vec2 m = vec2(p.x / ${NARROW} + ${(W / 2).toFixed(1)}, p.z + ${(H / 2).toFixed(1)}); float v = field(m); if (v < .035) continue; bool sure = chance > .5 && inside(m) > .5; float puff = noise(m * 1.3 / (tall / 15.) + seconds * .05) * .6 + noise(m * 3.1 / (tall / 15.) - seconds * .04) * .4; float h = sure ? tall * (.05 + .34 * v) * smoothstep(.03, .12, v) : top(v * (.8 + .42 * puff));
      if (p.y > h) continue; float up = p.y / h, thick = smoothstep(0., .35, 1. - up) * (sure ? .5 + 1.6 * v : .35 + 5.5 * v * v + .8 * v) * each * 9.; float over = top(field(m + vec2(-.9, -1.2) * tall / 15.) * .95); float shade = sure ? 1. : mix(1., .42, smoothstep(0., .5, (over - p.y) / tall * 2.));
      vec3 c = (sure ? hope(v) : paint(v)) * mix(.30, 1.12, up * up) * shade + (sure ? hope(v) : paint(v)) * .22 * v; float k = 1. - exp(-thick); sum += light * k * c; light *= 1. - k; if (light < .02) break; }
    o = vec4(sum, 1. - light); }`);
const drops = program(WORLD + LOOK + `uniform vec4 area; uniform float tall, seconds; out float shine; float h(float n) { return fract(sin(n * 78.233) * 43758.5453); }
  void main() { float n = float(gl_VertexID >> 1); vec2 p = area.xy + vec2(h(n), h(n + .37)) * area.zw; float v = field(p); float high = tall * (.12 + .9 * v * v); float t = fract(h(n + .71) + seconds * (.9 + .5 * h(n + .13))); float y = high * (1. - t) - float(gl_VertexID & 1) * tall * .05; shine = v > .2 && y > 0. ? .30 * smoothstep(.2, .5, v) : 0.; gl_Position = shine > 0. ? view * vec4(world(p, y), 1.) : vec4(2., 2., 2., 1.); }`,
  `in float shine; out vec4 o; void main() { o = vec4(vec3(.75, .93, 1.) * shine, shine); }`);
const beam = program(WORLD + `uniform vec2 spot; uniform float tall, size; out vec2 q; void main() { int k = gl_VertexID; if (k < 6) { q = vec2[6](vec2(-1, 0), vec2(1, 0), vec2(-1, 1), vec2(1, 0), vec2(1, 1), vec2(-1, 1))[k]; vec4 a = view * vec4(world(spot, q.y * tall * 1.5), 1.); a.x += q.x * .006 * a.w; gl_Position = a; }
  else { q = vec2[6](vec2(-1, -1), vec2(1, -1), vec2(-1, 1), vec2(1, -1), vec2(1, 1), vec2(-1, 1))[k - 6] + 4.; vec3 w = world(spot, .05); w.xz += (q - 4.) * size; gl_Position = view * vec4(w, 1.); } }`,
  `uniform float seconds; in vec2 q; out vec4 o; void main() { float a; if (q.x < 2.) a = exp(-abs(q.x) * 3.4) * (1. - q.y) * .85; else { float r = length(q - 4.), t = fract(seconds * .5); a = exp(-abs(r - .28) * 26.) + exp(-abs(r - t) * 18.) * (1. - t) * .7; } o = vec4(vec3(1.) * a, a); }`);
const tile = program(QUAD, FIELD + PAINT + `uniform sampler2D map; in vec2 uv; out vec4 o; void main() { vec2 p = box + vec2(uv.x, 1. - uv.y) * ${SIDE}.; float v = rain(p); vec3 c = texture(map, (p + 60.) / vec2(${W + 120}., ${H + 120}.)).rgb * .9; o = vec4(mix(c, paint(v), smoothstep(.03, .22, v)), 1.); }`);

const texture = (target, unit, filter = gl.LINEAR) => { const t = gl.createTexture(); gl.activeTexture(gl.TEXTURE0 + unit); gl.bindTexture(target, t); gl.texParameteri(target, gl.TEXTURE_MIN_FILTER, filter); gl.texParameteri(target, gl.TEXTURE_MAG_FILTER, gl.LINEAR); gl.texParameteri(target, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE); gl.texParameteri(target, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE); return t; };
gl.pixelStorei(gl.UNPACK_ALIGNMENT, 1);
const [SKY, FUTURES, FLOW, WIDE, NEAR, MAP] = [0, 1, 2, 3, 4, 5];
texture(gl.TEXTURE_2D_ARRAY, SKY); gl.texStorage3D(gl.TEXTURE_2D_ARRAY, 1, gl.R8, W, H, 10); texture(gl.TEXTURE_2D_ARRAY, FUTURES); gl.texStorage3D(gl.TEXTURE_2D_ARRAY, 1, gl.R8, SIDE, SIDE, COUNT * NEXT); texture(gl.TEXTURE_2D, FLOW); gl.texStorage2D(gl.TEXTURE_2D, 1, gl.RG16F, ACROSS, DOWN);
const target = (unit, w, h) => { const t = texture(gl.TEXTURE_2D, unit, gl.LINEAR_MIPMAP_LINEAR); gl.texStorage2D(gl.TEXTURE_2D, 6, gl.R16F, w, h); const f = gl.createFramebuffer(); gl.bindFramebuffer(gl.FRAMEBUFFER, f); gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, t, 0); gl.clearColor(0, 0, 0, 1); gl.clear(gl.COLOR_BUFFER_BIT); gl.bindFramebuffer(gl.FRAMEBUFFER, null); return {f, w, h, unit}; };
const wide = target(WIDE, W, H), near = target(NEAR, 512, 512), empty = gl.createVertexArray();

// ---- the map
const map = await (await fetch('map.json')).json(), lineArray = gl.createVertexArray(); let lineCount = 0;
{ const c = document.createElement('canvas'), s = 2.2; c.width = (W + 120) * s; c.height = (H + 120) * s; const g = c.getContext('2d'); g.scale(s, s); g.translate(60, 60);
  const shape = list => { g.beginPath(); for (const r of list) { for (let i = 0; i < r.length; i += 2) g[i ? 'lineTo' : 'moveTo'](r[i] / 10, r[i + 1] / 10); g.closePath(); } };
  g.fillStyle = '#03070d'; g.fillRect(-60, -60, W + 120, H + 120); shape(map.land); g.shadowColor = '#1c4a66'; g.shadowBlur = 26; g.fillStyle = '#0a141e'; g.fill(); g.shadowBlur = 0; g.strokeStyle = '#27475c'; g.lineWidth = .7; g.stroke(); shape(map.lakes); g.fillStyle = '#03070d'; g.fill(); g.lineWidth = .4; g.stroke();
  g.globalCompositeOperation = 'lighter'; for (const [, x, y, people] of map.cities) { const r = 3 + Math.sqrt(people) / 9, h = g.createRadialGradient(x, y, 0, x, y, r); h.addColorStop(0, 'rgba(255,206,130,.55)'); h.addColorStop(.25, 'rgba(240,160,80,.20)'); h.addColorStop(1, 'rgba(200,120,60,0)'); g.fillStyle = h; g.fillRect(x - r, y - r, 2 * r, 2 * r); }
  texture(gl.TEXTURE_2D, MAP, gl.LINEAR_MIPMAP_LINEAR); gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA8, gl.RGBA, gl.UNSIGNED_BYTE, c); gl.generateMipmap(gl.TEXTURE_2D);
  const ends = []; for (const r of [...map.states, ...map.borders]) for (let i = 2; i < r.length; i += 2) ends.push(r[i - 2] / 10, r[i - 1] / 10, r[i] / 10, r[i + 1] / 10); lineCount = ends.length / 2;
  gl.bindVertexArray(lineArray); gl.bindBuffer(gl.ARRAY_BUFFER, gl.createBuffer()); gl.bufferData(gl.ARRAY_BUFFER, new Float32Array(ends), gl.STATIC_DRAW); const a = gl.getAttribLocation(line.p, 'a'); gl.enableVertexAttribArray(a); gl.vertexAttribPointer(a, 2, gl.FLOAT, false, 0, 0); }

// ---- what the page knows
const box = [800, 400], shownBox = [800, 400]; let storm = null, storms = [], known = PAST, time = null, number = 0, dreamed = 0, futures = null, dream = [], spot = null, look = 0, picked = false, at = 0, playing = true, held = 0, waiting = false, socket, ready = false;
const camera = {x: W / 2, y: H / 2 + 20, far: 1050, yaw: 0, pitch: 1.02}, goal = {...camera}; let flight = null;
const say = html => $('says').innerHTML = html, escape = s => s.replace(/[&<>]/g, c => ({'&': '&amp;', '<': '&lt;', '>': '&gt;'}[c]));
const fly = (to, ms) => { Object.assign(goal, to); flight = {from: {...camera}, start: performance.now(), ms}; };
const close = ms => fly({x: box[0] + SIDE / 2, y: box[1] + SIDE / 2 + 12, far: 186, yaw: -.32, pitch: .86}, ms), away = ms => fly({x: W / 2 + 40, y: H / 2 + 60, far: 900, yaw: 0, pitch: 1.02}, ms);
const nearest = (x, y, most) => { let best = null, d = most; for (const c of map.cities) { const e = Math.hypot(c[1] - x, c[2] - y); if (e < d) { d = e; best = c; } } return best; };

const connect = () => { socket = new WebSocket(`ws://${location.host}/rain`); socket.binaryType = 'arraybuffer'; socket.onclose = () => setTimeout(connect, 1000);
  socket.onmessage = e => { const v = new DataView(e.data); if (v.getInt32(0, true) !== number) return; dream.push({step: v.getInt32(4, true), steps: v.getInt32(8, true), millis: v.getFloat32(12, true), rain: new Uint8Array(e.data, 16)}); }; };
const imagine = () => { number++; dream = []; dreamed = 0; futures = null; delete document.body.dataset.done; $('bars').classList.remove('on'); $('says').classList.add('dreaming'); say('Eight futures form out of noise'); at = 3.0; held = 0; if (look >= 8) setLook(0); picked = false;
  const go = () => socket.readyState === 1 ? socket.send(JSON.stringify({number, storm: storm.id, left: Math.round(box[0]), top: Math.round(box[1])})) : setTimeout(go, 100); go(); };
const frame = (x, y) => { box[0] = Math.min(W - SIDE, Math.max(0, Math.round(x - SIDE / 2))); box[1] = Math.min(H - SIDE, Math.max(0, Math.round(y - SIDE / 2))); };
const zone = () => { const lon = -130 + (box[0] + 64) * .04; return lon < -114.5 ? 'America/Los_Angeles' : lon < -102 ? 'America/Denver' : lon < -86 ? 'America/Chicago' : 'America/New_York'; };

async function open(next, first) {
  storm = next; waiting = Boolean(time); at = 0; spot = null; futures = null; number++; dream = []; $('bars').classList.remove('on'); $('says').classList.add('dreaming'); say(next.id === 'live' ? 'Asking NOAA for the last half hour' : 'Reading the radar'); for (const b of document.querySelectorAll('[data-storm]')) b.classList.toggle('on', b.dataset.storm === next.id); $('live').classList.toggle('on', next.id === 'live');
  const answer = await fetch('api/sky/' + next.id); if (storm !== next) return; if (!answer.ok) { say('The radar does not answer. Try again in a minute.'); return; }
  waiting = false; known = Number(answer.headers.get('X-Pictures')); time = new Date(answer.headers.get('X-Time') + (answer.headers.get('X-Time').length < 17 ? ':00Z' : 'Z')); const all = await answer.arrayBuffer(); if (storm !== next) return;
  gl.activeTexture(gl.TEXTURE0 + SKY); gl.texSubImage3D(gl.TEXTURE_2D_ARRAY, 0, 0, 0, 0, W, H, known, gl.RED, gl.UNSIGNED_BYTE, new Uint8Array(all, 0, known * W * H)); gl.activeTexture(gl.TEXTURE0 + FLOW); gl.texSubImage2D(gl.TEXTURE_2D, 0, 0, 0, ACROSS, DOWN, gl.RG, gl.FLOAT, new Float32Array(all.slice(known * W * H)));
  if (next.id === 'live') { const [x, y] = wettest(new Uint8Array(all, 3 * W * H, W * H)); frame(x, y); } else frame(next.x, next.y); shownBox[0] = box[0]; shownBox[1] = box[1];
  $('came').disabled = known <= PAST; $('came').title = known > PAST ? 'What the radar saw later' : 'Nobody knows yet'; title(); at = 0; playing = true;
  if (first) { away(0); await new Promise(r => setTimeout(r, 1100)); close(2600); setTimeout(imagine, 1500); } else { close(1600); setTimeout(imagine, 700); } }
const wettest = now => { let best = [W / 2, H / 2], most = -1; for (let y = 0; y + SIDE <= H; y += 16) for (let x = 0; x + SIDE <= W; x += 16) { let s = 0; for (let k = 0; k < DOTS; k += 7) { const v = now[(y + (k >> 7)) * W + x + (k & 127)]; s += v > 60 ? v : 0; } if (s > most) { most = s; best = [x + 64, y + 64]; } } return best; };
const title = () => { const c = nearest(box[0] + 64, box[1] + 64, 90); $('where').textContent = `${storm.name}${storm.id === 'live' && c ? ', near ' + c[0] : ''}, ${time.toLocaleDateString('en-US', {timeZone: zone(), month: 'long', day: 'numeric', year: 'numeric'})}`; };

// ---- one place, eight futures
const wetAt = (i, k, x, y) => { x -= box[0]; y -= box[1]; const u = Math.min(SIDE - 2, Math.max(0, x - .5)), v = Math.min(SIDE - 2, Math.max(0, y - .5)), a = u | 0, b = v | 0, f = u - a, g = v - b, o = (i * NEXT + k) * DOTS + b * SIDE + a, r = futures; return (1 - g) * ((1 - f) * r[o] + f * r[o + 1]) + g * ((1 - f) * r[o + SIDE] + f * r[o + SIDE + 1]); };
const counts = (x, y) => Array.from({length: NEXT}, (_, k) => { let n = 0; for (let i = 0; i < COUNT; i++) n += wetAt(i, k, x, y) >= RAIN; return n; });
const ever = (x, y) => { let n = 0; for (let i = 0; i < COUNT; i++) { let wet = false; for (let k = 0; k < NEXT; k++) wet ||= wetAt(i, k, x, y) >= RAIN; n += wet; } return n; };
const inFrame = (x, y, m = 0) => x > box[0] + m && y > box[1] + m && x < box[0] + SIDE - m && y < box[1] + SIDE - m;
const choose = () => { let best = [box[0] + 64, box[1] + 64], most = -1; for (const c of map.cities) if (inFrame(c[1], c[2], 8)) { const n = ever(c[1], c[2]), s = (n > 0 && n < 8 ? 10 : n ? 5 : 0) - Math.abs(n - 5.5) + Math.log(c[3]) / 2; if (s > most) { most = s; best = [c[1], c[2]]; } } return best; };
const NUMBERS = ['None', 'One', 'Two', 'Three', 'Four', 'Five', 'Six', 'Seven', 'All eight'];
function tell() {
  if (!futures || !spot) return; const c = nearest(spot[0], spot[1], 9), here = c ? c[0] : 'this place', list = counts(...spot), n = ever(...spot); $('says').classList.remove('dreaming');
  say(n === 0 ? `<b>No rain</b> at ${escape(here)} in any of the eight futures` : n === 8 ? `<b>All eight</b> futures bring rain to ${escape(here)} within the hour` : `<b>${NUMBERS[n]} of eight</b> futures ${n === 1 ? 'brings' : 'bring'} rain to ${escape(here)} within the hour`);
  $('bars').innerHTML = list.map((n, k) => `<div data-k="${k}"><i>${Array.from({length: COUNT}, (_, i) => `<u class="${i < n ? 'wet' : ''}"></u>`).join('')}</i>${(k + 1) * 10} min</div>`).join(''); $('bars').classList.add('on'); }

// ---- the camera
const mat = (a, b) => { const r = new Float32Array(16); for (let i = 0; i < 4; i++) for (let j = 0; j < 4; j++) for (let k = 0; k < 4; k++) r[i * 4 + j] += b[i * 4 + k] * a[k * 4 + j]; return r; };
const invert = m => { const r = [], a = Array.from(m), n = 4, b = Array.from({length: 16}, (_, i) => i % 5 ? 0 : 1); for (let c = 0; c < n; c++) { let p = c; for (let i = c; i < n; i++) if (Math.abs(a[i * n + c]) > Math.abs(a[p * n + c])) p = i; for (let k = 0; k < n; k++) { [a[c * n + k], a[p * n + k]] = [a[p * n + k], a[c * n + k]]; [b[c * n + k], b[p * n + k]] = [b[p * n + k], b[c * n + k]]; } const d = a[c * n + c]; for (let k = 0; k < n; k++) { a[c * n + k] /= d; b[c * n + k] /= d; } for (let i = 0; i < n; i++) if (i !== c) { const f = a[i * n + c]; for (let k = 0; k < n; k++) { a[i * n + k] -= f * a[c * n + k]; b[i * n + k] -= f * b[c * n + k]; } } } return new Float32Array(b); };
let view, back, eye;
const see = now => {
  if (flight) { const t = flight.ms ? Math.min(1, (now - flight.start) / flight.ms) : 1, s = t * t * t * (t * (6 * t - 15) + 10); for (const k in goal) camera[k] = k === 'far' ? Math.exp(Math.log(flight.from.far) * (1 - s) + Math.log(goal.far) * s) : flight.from[k] + (goal[k] - flight.from[k]) * s; if (t === 1) flight = null; }
  const yaw = camera.yaw + (still ? 0 : Math.sin(now / 9000) * .05), c = Math.cos(camera.pitch), s = Math.sin(camera.pitch), tx = (camera.x - W / 2) * NARROW, tz = camera.y - H / 2; eye = [tx + camera.far * c * Math.sin(yaw), camera.far * s, tz + camera.far * c * Math.cos(yaw)];
  const f = [tx - eye[0], -eye[1], tz - eye[2]], l = Math.hypot(...f); for (let i = 0; i < 3; i++) f[i] /= l; const r = [-f[2], 0, f[0]], q = Math.hypot(r[0], r[2]); r[0] /= q; r[2] /= q; const u = [r[1] * f[2] - r[2] * f[1], r[2] * f[0] - r[0] * f[2], r[0] * f[1] - r[1] * f[0]], dot = a => a[0] * eye[0] + a[1] * eye[1] + a[2] * eye[2];
  const v = new Float32Array([r[0], u[0], -f[0], 0, r[1], u[1], -f[1], 0, r[2], u[2], -f[2], 0, -dot(r), -dot(u), dot(f), 1]), zoom = 1 / Math.tan(.36), ratio = canvas.width / canvas.height, n = camera.far * .05, m = camera.far * 6;
  view = mat(new Float32Array([zoom / Math.min(ratio, 1.78) * (ratio > 1.78 ? 1.78 / ratio : 1), 0, 0, 0, 0, zoom * (ratio < 1.78 ? ratio / 1.78 : 1), 0, 0, -.03, .07, -(m + n) / (m - n), -1, 0, 0, -2 * m * n / (m - n), 0]), v); back = invert(view); };
const project = (x, y, up = 0) => { const p = [(x - W / 2) * NARROW, up, y - H / 2, 1], o = [0, 1, 2, 3].map(i => p.reduce((s, v, k) => s + v * view[k * 4 + i], 0)); return [(o[0] / o[3] + 1) / 2 * innerWidth, (1 - o[1] / o[3]) / 2 * innerHeight, o[3]]; };
const pick = (px, py) => { const n = [px / innerWidth * 2 - 1, 1 - py / innerHeight * 2, 1, 1], o = [0, 1, 2, 3].map(i => n.reduce((s, v, k) => s + v * back[k * 4 + i], 0)), d = [0, 1, 2].map(i => o[i] / o[3] - eye[i]), t = -eye[1] / d[1]; return t > 0 ? [(eye[0] + d[0] * t) / NARROW + W / 2, eye[2] + d[2] * t + H / 2] : null; };

// ---- drawing
const still = matchMedia('(prefers-reduced-motion: reduce)').matches; let frames = 0, last = performance.now();
const use = (q, values) => { gl.useProgram(q.p); for (const k in values) { const at = q.at[k], v = values[k]; if (at === undefined) continue; if (typeof v === 'number') (INTS.has(k) ? gl.uniform1i(at, v) : gl.uniform1f(at, v)); else if (v.length === 16) gl.uniformMatrix4fv(at, false, v); else gl[`uniform${v.length}fv`](at, v); } };
const INTS = new Set(['sky', 'futures', 'flow', 'wide', 'near', 'map', 'look', 'known']), units = {sky: SKY, futures: FUTURES, flow: FLOW, wide: WIDE, near: NEAR, map: MAP};
const full = () => { gl.bindVertexArray(empty); gl.drawArrays(gl.TRIANGLES, 0, 3); };
const into = (t, q, values) => { gl.bindFramebuffer(gl.FRAMEBUFFER, t.f); gl.viewport(0, 0, t.w, t.h); use(q, {...units, ...values}); full(); gl.activeTexture(gl.TEXTURE0 + t.unit); gl.generateMipmap(gl.TEXTURE_2D); };
function draw(now) {
  requestAnimationFrame(draw); const dt = Math.min(.1, (now - last) / 1000); last = now; frames++;
  const ratio = Math.min(devicePixelRatio, 1.5), w = Math.round(innerWidth * ratio), h = Math.round(innerHeight * ratio); if (canvas.width !== w || canvas.height !== h) { canvas.width = w; canvas.height = h; }
  see(now); if (!storm || !time) return; const dreaming = !futures;
  if (dream.length && now - dreamed > 75) { const d = dream.shift(); dreamed = now; gl.activeTexture(gl.TEXTURE0 + FUTURES); gl.texSubImage3D(gl.TEXTURE_2D_ARRAY, 0, 0, 0, 0, SIDE, SIDE, COUNT * NEXT, gl.RED, gl.UNSIGNED_BYTE, d.rain); at = 3 + 3.2 * d.step / d.steps;
    if (d.step === d.steps) { futures = d.rain.slice(); spot ??= choose(); if (!inFrame(...spot)) spot = choose(); tell(); $('speed').textContent = `eight futures in ${d.millis.toFixed(0)} ms`; document.body.dataset.done = number; at = 3; } }
  else if (playing && !drag?.time && (futures || at < 3)) { if (held > 0) held -= dt; else { at += dt * (at < 3 ? 1.9 : .82); if (at >= 9) { at = 9; held = .9; playing = 'end'; } } if (playing === 'end' && held <= 0) { playing = true; at = 0; if (!picked) setLook((look + 1) % COUNT, false); } }
  at = Math.min(at, 9); if (waiting && at >= 2.98) at = 0; if (dreaming && !dream.length && at > 3 && !dreamed) at = 3;
  for (const i of [0, 1]) shownBox[i] += (box[i] - shownBox[i]) * Math.min(1, dt * 9); const real = look === 9 && known > PAST, shared = {at, look: real ? 9 : look > 8 ? 0 : look, known, box}; gl.disable(gl.BLEND); into(wide, country, shared); into(near, region, shared);
  gl.bindFramebuffer(gl.FRAMEBUFFER, null); gl.viewport(0, 0, w, h); const ahead = Math.min(1, Math.max(0, (at - 3) * 3)), scene = {...units, view, back, eye, box: shownBox, dim: 1 - (real ? .25 : .5) * ahead * Math.min(1, 300 / camera.far), chance: look === 8 && at > 3 ? 1 : 0, tall: Math.min(64, Math.max(17, camera.far * .088)), seconds: still ? 0 : now / 1000, frame: still ? 0 : frames % 64, far: camera.far};
  use(ground, scene); gl.clearColor(.010, .019, .032, 1); gl.clear(gl.COLOR_BUFFER_BIT); gl.bindVertexArray(empty); gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4);
  gl.enable(gl.BLEND); gl.blendFunc(gl.ONE, gl.ONE_MINUS_SRC_ALPHA); use(line, {...scene, tint: [.16, .27, .35, .55]}); gl.bindVertexArray(lineArray); gl.drawArrays(gl.LINES, 0, lineCount);
  use(cloud, scene); full(); if (!still && !scene.chance) { use(drops, {...scene, area: camera.far < 420 ? [shownBox[0] - 20, shownBox[1] - 20, SIDE + 40, SIDE + 40] : [0, 0, W, H]}); gl.bindVertexArray(empty); gl.drawArrays(gl.LINES, 0, 18000); }
  if (spot && futures) { use(beam, {...scene, spot, size: 5}); gl.bindVertexArray(empty); gl.drawArrays(gl.TRIANGLES, 0, 12); } gl.disable(gl.BLEND);
  gl.enable(gl.SCISSOR_TEST); tiles.forEach((t, i) => { const r = t.getBoundingClientRect(), x = Math.round(r.left * ratio), y = Math.round(h - r.bottom * ratio), a = Math.round(r.width * ratio), b = Math.round(r.height * ratio); gl.viewport(x, y, a, b); gl.scissor(x + 1, y + 1, a - 2, b - 2); use(tile, {...units, ...shared, look: i, at: Math.max(at, 3)}); full(); }); gl.disable(gl.SCISSOR_TEST);
  words(); }
const labels = new Map();
function words() {
  const taken = [], shown = new Set(), edge = innerWidth - $('tiles').clientWidth - 40; const put = (key, text, x, y, kind) => { const w = text.length * 7 + 14; if (kind !== 'place' && (x < 6 || x + w > edge || y < 60 || y > innerHeight - 165 || taken.some(([a, b, c]) => Math.abs(y - b) < 18 && x < a + c && x + w > a))) return; taken.push([x, y, w]); shown.add(key); let e = labels.get(key); if (!e) { e = document.createElement('span'); e.textContent = text; e.className = kind; $('cities').append(e); labels.set(key, e); } e.style.transform = `translate(${x.toFixed(1)}px, ${(y - 9).toFixed(1)}px)`; };
  const head = $('says').getBoundingClientRect(); taken.push([0, head.top, head.right, 0]); if (spot && futures) { const c = nearest(...spot, 9), [x, y] = project(...spot); put('place' + (c?.[0] ?? ''), c?.[0] ?? '', x + 12, y + 16, 'place'); }
  let n = 0; for (const c of map.cities) { if (n >= (camera.far < 420 ? 14 : 16)) break; if (camera.far > 420 && !c[4]) continue; const [x, y, d] = project(c[1], c[2]); if (d < 0 || (x < head.right && y < innerHeight * .55) || (spot && nearest(...spot, 9) === c)) continue; const before = shown.size; put(c[0], c[0], x - 3, y, ''); n += shown.size - before; }
  for (const [k, e] of labels) if (!shown.has(k)) { e.remove(); labels.delete(k); }
  const minutes = Math.round((at - 3) * 10); $('knob').style.left = `${at / 9 * 100}%`; $('track').setAttribute('aria-valuenow', minutes); const clock = new Date(+time + (at - 3) * 600000).toLocaleTimeString('en-US', {timeZone: zone(), hour: 'numeric', minute: '2-digit'}), text = `${clock}<small>${minutes === 0 ? 'now' : minutes < 0 ? `${-minutes} min ago, radar` : look === 9 ? `${minutes} min later, radar` : look === 8 ? `in ${minutes} min, chance of rain` : `in ${minutes} min, future ${look + 1} of 8`}</small>`; if ($('clock').innerHTML !== text) $('clock').innerHTML = text;
  for (const b of $('bars').children) b.classList.toggle('now', Math.abs((Number(b.dataset.k) + 1) * 10 - minutes) < 5); }

// ---- buttons
const tiles = Array.from({length: COUNT}, (_, i) => { const b = document.createElement('button'); b.className = 'tile'; b.innerHTML = `<span>${i + 1}</span>`; b.ariaLabel = `Future ${i + 1}`; b.onclick = () => { picked = true; setLook(i); if (at < 3) at = 3; }; $('tiles').append(b); return b; });
const setLook = (n, _) => { look = n; tiles.forEach((t, i) => t.classList.toggle('on', i === n)); $('chance').classList.toggle('on', n === 8); $('came').classList.toggle('on', n === 9); };
$('chance').onclick = () => { picked = true; setLook(look === 8 ? 0 : 8); if (at < 3.5) at = 3.5; }; $('came').onclick = () => { picked = true; setLook(look === 9 ? 0 : 9); if (at < 3) at = 3; };
$('play').onclick = () => { playing = !playing; $('play').textContent = playing ? '❚❚' : '▶'; }; $('far').onclick = () => away(1600); $('again').onclick = () => storm && imagine(); $('live').onclick = () => open({id: 'live', name: 'The latest radar'});
let drag = null; const slide = e => { const r = $('track').getBoundingClientRect(); at = Math.min(1, Math.max(0, (e.clientX - r.left) / r.width)) * 9; held = .6; };
$('track').onpointerdown = e => { $('track').setPointerCapture(e.pointerId); drag = {time: true}; slide(e); }; $('track').onpointermove = e => drag?.time && slide(e); $('track').onpointerup = () => drag = null; $('track').onkeydown = e => { const d = {ArrowRight: 1, ArrowLeft: -1}[e.key]; if (d) { at = Math.min(9, Math.max(0, at + d * .5)); held = 1.5; e.preventDefault(); } };
canvas.onpointerdown = e => { canvas.setPointerCapture(e.pointerId); drag = {x: e.clientX, y: e.clientY, sx: e.clientX, sy: e.clientY, moved: false}; };
canvas.onpointermove = e => { if (!drag || drag.time) return; if (Math.hypot(e.clientX - drag.sx, e.clientY - drag.sy) > 5) drag.moved = true; if (drag.moved) { flight = null; camera.yaw -= (e.clientX - drag.x) * .004; camera.pitch = Math.min(1.45, Math.max(.32, camera.pitch + (e.clientY - drag.y) * .004)); } drag.x = e.clientX; drag.y = e.clientY; };
canvas.onpointerup = e => { const click = drag && !drag.moved; drag = null; if (!click || !storm) return; const p = pick(e.clientX, e.clientY); if (!p || p[0] < 0 || p[1] < 0 || p[0] > W || p[1] > H) return; if (inFrame(...p) && futures && camera.far < 420) { spot = p; const c = nearest(...p, 4); if (c) spot = [c[1], c[2]]; tell(); } else { frame(...p); spot = null; title(); close(1300); imagine(); } };
canvas.addEventListener('wheel', e => { e.preventDefault(); flight = null; camera.far = Math.min(1300, Math.max(60, camera.far * Math.exp(e.deltaY * .001))); }, {passive: false});
$('show-code').onclick = async () => { const code = await (await fetch('api/code')).json(), names = {futures: 'Noise becomes eight futures', drift: 'Kernel: where the rain goes', network: 'The network'}; const show = k => { $('code').querySelector('pre').textContent = code[k]; for (const b of $('code-tabs').children) b.classList.toggle('on', b.dataset.k === k); }; $('code-tabs').innerHTML = ''; for (const k in names) { const b = document.createElement('button'); b.textContent = names[k]; b.dataset.k = k; b.onclick = () => show(k); $('code-tabs').append(b); } show('futures'); $('code').showModal(); }; $('close').onclick = () => $('code').close();

// ---- start
setLook(0); connect(); requestAnimationFrame(draw);
for (;;) { const s = await (await fetch('api/status')).json().catch(() => ({})); if (s.problem) { say('The network did not start: ' + escape(s.problem)); break; } if (s.ready) { const v = await (await fetch('api/server')).json(); $('server').innerHTML = `<b>Quarkus ${escape(v.version)} is running</b> &nbsp; Java ${v.java}, page up in ${(v.startMillis / 1000).toFixed(2)} s${v.aotCache ? ' with a Leyden cache' : ''}, network on the ${escape(s.device)} after ${(v.gpuMillis / 1000).toFixed(1)} s`; ready = true; break; } $('server').textContent = 'The network is compiled for the GPU'; await new Promise(r => setTimeout(r, 250)); }
storms = await (await fetch('api/storms')).json(); for (const s of storms) { const b = document.createElement('button'); b.textContent = s.name; b.dataset.storm = s.id; b.onclick = () => open(s); $('storms').append(b); }
if (ready) { document.body.dataset.ready = 'yes'; await open(storms[0], true); }
