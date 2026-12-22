import { build } from 'esbuild'
import { copyFile, mkdir, readFile, writeFile } from 'node:fs/promises'

const out = 'common/build/dashboard'
await mkdir(out, { recursive: true })
await build({
  entryPoints: ['dashboard/deck.jsx'],
  define: { __BLUEMAP_BRIDGE__: JSON.stringify(await readFile('dashboard/mindcraft.js', 'utf8')) },
  outfile: out + '/deck.js',
  bundle: true,
  minify: true,
  legalComments: 'inline',
  target: 'es2022',
})
for (const name of ['index.html', 'panel.css']) await copyFile('dashboard/' + name, out + '/' + name)
const notices = await Promise.all(['react', 'react-dom', 'scheduler', 'lucide-react'].map(async name =>
  name + '\n' + await readFile('node_modules/' + name + '/LICENSE', 'utf8')))
await writeFile(out + '/LICENSES.txt', notices.join('\n\n'))
