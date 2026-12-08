// Builds a patch index for Allegro's DIGMID software wavetable driver from a
// TiMidity-style config (ultra.cfg), which is what the web port uses.
//
// DIGMID wants one program per line, numbered from 1, and percussion entries
// inside a begin_multipatch/end_multipatch block keyed by MIDI note. TiMidity
// numbers programs from 0, so melodic entries shift by one; its percussion
// notes already match.
//
//   node make-digmid-cfg.js  ->  digmid.cfg

const fs = require('fs');

const source = 'ultra.cfg';
const target = 'digmid.cfg';

let mode = null;
const melodic = [];
const drums = [];

for (const raw of fs.readFileSync(source, 'utf-8').split('\n')) {
  const line = raw.trim();
  if (!line || line.startsWith('#')) continue;
  if (line.startsWith('bank')) { mode = 'bank'; continue; }
  if (line.startsWith('drumset')) { mode = 'drum'; continue; }

  const match = line.match(/^(\d+)\s+(\S+)/);
  if (!match || !mode) continue;

  const [note, file] = [Number(match[1]), match[2]];
  if (mode === 'bank') melodic.push([note + 1, file]);
  else drums.push([note, file]);
}

const out = [
  '# Patch index for the Allegro DIGMID driver.',
  `# Generated from ${source} by make-digmid-cfg.js - do not edit.`,
  '',
];

for (const [program, file] of melodic) out.push(`${program} ${file}`);

out.push('', '129-256 begin_multipatch default blank');
for (const [note, file] of drums) out.push(`\t${note} ${file}`);
out.push('end_multipatch', '');

fs.writeFileSync(target, out.join('\n'));
console.log(`${target}: ${melodic.length} programs, ${drums.length} drum notes`);
