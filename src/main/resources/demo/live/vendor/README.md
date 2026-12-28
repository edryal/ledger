# Vendored libraries

Unchanged copies from npm, so the demo needs no Node.js and works offline.
`index.html` maps the names used in `import` to these files.

| File | Package | From |
|---|---|---|
| `preact.js` | `preact` 11.3.0, MIT | `dist/preact.mjs` |
| `preact-hooks.js` | `preact` 11.3.0, MIT | `hooks/dist/hooks.mjs` |
| `htm.js` | `htm` 3.1.1, Apache-2.0 | `dist/htm.mjs` |

To update: `npm pack preact`, unpack, copy the files, change the versions here.
