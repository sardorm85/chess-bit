/* Офлайн-режим. Версия меняется при каждой сборке — тогда телефон сам скачает обновление. */
const CACHE='chess-bit-92b80df0fa';
const CORE=['./','manifest.webmanifest','icon-192.png','icon-512.png','icon-mask-512.png'];
const FONT='https://fonts.googleapis.com/css2?family=Rubik:wght@400;500;700&display=swap';
self.addEventListener('install',e=>e.waitUntil((async()=>{
  const c=await caches.open(CACHE);
  await c.addAll(CORE.map(u=>new Request(u,{cache:'reload'})));
  try{ /* шрифт не обязателен: без него работает системный */
    const r=await fetch(FONT);if(r.ok){await c.put(FONT,r.clone());
      const urls=[...new Set([...(await r.text()).matchAll(/url\((https:[^)]+)\)/g)].map(m=>m[1]))];
      await Promise.all(urls.map(async u=>{const f=await fetch(u);if(f.ok)await c.put(u,f)}))}
  }catch(err){}
  await self.skipWaiting()})()));
self.addEventListener('activate',e=>e.waitUntil((async()=>{
  for(const k of await caches.keys())if(k.startsWith('chess-bit-')&&k!==CACHE)await caches.delete(k);
  await self.clients.claim()})()));
self.addEventListener('fetch',e=>{
  if(e.request.method!=='GET')return;
  /* другие адреса (например, APK) не подменяем программой */
  if(e.request.mode==='navigate'&&!/(\/|\/index\.html)$/.test(new URL(e.request.url).pathname))return;
  e.respondWith((async()=>{const c=await caches.open(CACHE);
    const hit=e.request.mode==='navigate'?await c.match('./'):await c.match(e.request.url);
    return hit||fetch(e.request)})())});
