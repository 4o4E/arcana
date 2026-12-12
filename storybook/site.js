const nav = document.querySelector('#catalog-nav');
const menu = document.querySelector('#menu-toggle');
const filter = document.querySelector('#catalog-filter');
const statusText = document.querySelector('#no-matches');
const groups = [...nav.querySelectorAll('details')];
const links = new Map([...nav.querySelectorAll('[data-search]')].map(link => [link.hash.slice(1), link]));
const routes = new Map([...document.querySelectorAll('[data-route-section]')].map(page => [page.id, page]));
const versions = document.querySelector('.versions-panel');
const inputs = [...versions.querySelectorAll('input')];
const mobile = matchMedia('(max-width: 48rem)');
const reducedMotion = matchMedia('(prefers-reduced-motion: reduce)');
const homeTitle = document.title;
let active, expanded, customVersions = false;

function menuOpen(open) {
  menu.setAttribute('aria-expanded', String(open));
  if (open) filter.focus({preventScroll: true});
}

function reveal(link) {
  const group = link?.closest('details');
  if (group) group.open = true;
}

// Match both resource paths and ordinary names, including English punctuation.
function normalize(value) {
  return value.normalize('NFKC').toLowerCase().replace(/[\s_:.'’\-]/g, '');
}

function search() {
  const query = normalize(filter.value);
  if (query && !expanded) expanded = groups.map(group => group.open);
  let count = 0;
  for (const link of links.values()) {
    link.hidden = !normalize(link.dataset.search).includes(query);
    if (!link.hidden) count++;
  }
  for (const [i, group] of groups.entries()) {
    group.hidden = !group.querySelector('a:not([hidden])');
    if (query) group.open = !group.hidden;
    else if (expanded) group.open = expanded[i];
  }
  if (!query) {
    expanded = undefined;
    reveal(links.get(active?.id));
  }
  statusText.textContent = !query ? '' : count ? `找到 ${count} 项` : '没有找到匹配项，请尝试名称或 ID。';
}

menu.addEventListener('click', () => menuOpen(menu.getAttribute('aria-expanded') !== 'true'));
filter.addEventListener('input', search);
nav.addEventListener('keydown', event => {
  if (event.key === 'Escape') {
    if (filter.value) {
      filter.value = '';
      search();
      filter.focus();
    } else if (mobile.matches) {
      menuOpen(false);
      menu.focus();
    }
  } else if (event.key === 'Enter' && event.target === filter && !event.isComposing) {
    nav.querySelector('[data-search]:not([hidden])')?.click();
  }
});
nav.addEventListener('click', event => {
  const link = event.target.closest('a');
  if (!link) return;
  menuOpen(false);
  if (link.hash === location.hash) showRoute();
});

function updateVersions() {
  const selected = new Set(inputs.filter(input => input.checked).map(input => input.value));
  for (const body of active.querySelectorAll('[data-version]')) {
    const hidden = !selected.has(body.dataset.version);
    if (body.hidden === hidden) continue;
    body.hidden = hidden;
    for (const video of body.querySelectorAll('video')) {
      if (hidden) video.pause();
      else {
        if (!video.hasAttribute('src')) video.src = video.dataset.src;
        if (!reducedMotion.matches) video.play().catch(() => { /* Native controls remain available. */ });
      }
    }
  }
  active.querySelector('table').hidden = selected.size === 0;
  active.querySelector('[data-no-versions]').hidden = selected.size !== 0;
}

versions.addEventListener('change', () => {
  customVersions = true;
  updateVersions();
});

function showRoute() {
  const id = location.hash.slice(1);
  if (id === 'content') {
    document.querySelector('#content').focus();
    return;
  }
  const next = routes.get(id) || routes.get('home');
  if (active && active !== next) {
    for (const video of active.querySelectorAll('video')) video.pause();
    for (const row of active.querySelectorAll('[data-version]')) row.hidden = true;
    active.hidden = true;
  }
  links.get(active?.id)?.removeAttribute('aria-current');
  active = next;
  menuOpen(false);
  if (filter.value) {
    filter.value = '';
    search();
  }
  const link = links.get(active.id);
  link?.setAttribute('aria-current', 'page');
  reveal(link);
  routes.get('home').hidden = active.id !== 'home';
  active.hidden = false;
  const table = active.querySelector('.table-wrap');
  versions.hidden = !table || !inputs.length;
  if (table) {
    table.before(versions);
    if (!customVersions) {
      // Prefer the two newest recordings of this particular entry, not the
      // two newest releases. A scene with no film still has a useful notice.
      const filmed = [...active.querySelectorAll('[data-version]')].filter(row => row.querySelector('video'));
      const first = filmed.slice(0, 2).map(row => row.dataset.version);
      inputs.forEach((input, i) => { input.checked = first.length ? first.includes(input.value) : i === 0; });
    }
    updateVersions();
  }
  document.title = active.id === 'home' ? homeTitle : `${active.dataset.routeSection} · Arcana 玩法图鉴`;
  if (location.hash) active.querySelector('h1, h2').focus({preventScroll: true});
  window.scrollTo(0, 0);
  if (!mobile.matches) link?.scrollIntoView({block: 'nearest'});
}

window.addEventListener('hashchange', showRoute);
showRoute();
