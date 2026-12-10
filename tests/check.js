// Run with: node tests/check.js   (no dependencies)
const fs = require('fs'), vm = require('vm'), path = require('path');
const html = fs.readFileSync(path.join(__dirname, '../app/src/main/assets/signalfinder/index.html'), 'utf8');
let fail = 0;
const ok = (c, m) => { console.log((c ? 'PASS ' : 'FAIL ') + m); if (!c) fail++; };

// 1. every inline script must parse
const scripts = [...html.matchAll(/<script(?![^>]*\bsrc=)[^>]*>([\s\S]*?)<\/script>/g)].map(m => m[1]);
ok(scripts.length > 0, 'found inline scripts (' + scripts.length + ')');
scripts.forEach((s, i) => { try { new vm.Script(s); ok(true, 'script ' + i + ' parses'); } catch (e) { ok(false, 'script ' + i + ' parses: ' + e.message); } });

// 2. no remote library dependencies
ok(!/cdnjs\.cloudflare\.com/.test(html), 'no CDN script or style');
ok(!/id="anCard"/.test(html), 'announcer card removed');

// 3. motion tracker: stays still when standing, moves when riding
const m = html.match(/\/\*TRACKER-START\*\/([\s\S]*?)\/\*TRACKER-END\*\//);
ok(!!m, 'tracker block present');
if (m) {
  const ctx = {}; vm.createContext(ctx);
  vm.runInContext(m[1] + ';this.Tracker=Tracker;', ctx);
  const T = new ctx.Tracker(); let st = null, t = 1e12;
  for (let i = 0; i < 40; i++) { st = T.push({ x: (Math.sin(i) * 1.2), y: (Math.cos(i * 1.7) * 1.2), acc: 5, spd: 0, t: t += 1000 }); }
  ok(st.state === 'still', 'standing with GPS jitter is still (got ' + st.state + ')');
  for (let i = 0; i < 25; i++) { st = T.push({ x: i * 10, y: 0, acc: 5, spd: 10, t: t += 1000 }); }
  ok(st.state === 'moving', 'riding at 10 m/s is moving (got ' + st.state + ')');
  ok(st.speed > 6 && st.speed < 14, 'filtered speed near 10 m/s (got ' + st.speed.toFixed(1) + ')');
}
process.exit(fail ? 1 : 0);
