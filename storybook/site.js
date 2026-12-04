const nav = document.querySelector('#catalog-nav');
const menu = document.querySelector('#menu-toggle');
const versions = document.querySelector('.versions-panel');
const versionInputs = [...versions.querySelectorAll('input')];
const sections = [...document.querySelectorAll('[data-route-section]')];
const routes = new Map(sections.flatMap(section => [
  [section.id, {section}],
  ...[...section.querySelectorAll('[data-take]')].map(entry => [entry.id, {section, entry}]),
]));
const links = new Map([...nav.querySelectorAll('a[href^="#"]')].map(link => [link.hash.slice(1), link]));
let active, currentLink;

function menuOpen(open) {
  menu.setAttribute('aria-expanded', open);
}

menu.addEventListener('click', () => menuOpen(menu.getAttribute('aria-expanded') !== 'true'));
nav.addEventListener('click', event => {
  if (event.target.closest('a')) menuOpen(false);
});

function reveal(link) {
  for (let group = link?.closest('details'); group; group = group.parentElement.closest('details')) group.open = true;
}

function showRoute() {
  const requested = location.hash.slice(1);
  const id = routes.has(requested) ? requested : 'spells';
  const {section, entry} = routes.get(id);
  if (active?.entry && active.entry !== entry) {
    for (const video of active.entry.querySelectorAll('video')) video.pause();
    active.entry.hidden = true;
    active.entry.lastElementChild.remove();
  }
  if (active?.section) active.section.hidden = true;
  if (currentLink) currentLink.removeAttribute('aria-current');

  section.hidden = false;
  const overview = section.querySelector('[data-overview]');
  if (overview) overview.hidden = Boolean(entry);
  versions.hidden = !entry || versionInputs.length === 0;
  const heading = section.querySelector('h2');
  heading.textContent = entry?.dataset.title ?? section.dataset.routeSection;
  document.title = `${heading.textContent} · Arcana 玩法实录`;
  if (entry) {
    if (active?.entry !== entry) entry.append(entry.firstElementChild.content.cloneNode(true));
    entry.hidden = false;
    updateVersions(entry);
  }
  currentLink = links.get(id);
  currentLink?.setAttribute('aria-current', 'page');
  reveal(currentLink);
  active = {section, entry};
  window.scrollTo(0, 0);
}

window.addEventListener('hashchange', showRoute);
showRoute();

const filter = document.querySelector('#catalog-filter');
const entries = [...nav.querySelectorAll('[data-index]')];
const groups = [...nav.querySelectorAll('details')];
const empty = document.querySelector('#no-matches');
let expanded;
filter.addEventListener('input', () => {
  const query = filter.value.trim().toLowerCase();
  if (query && !expanded) expanded = groups.map(group => group.open);
  let matches = 0;
  for (const entry of entries) {
    const link = entry.firstElementChild;
    entry.hidden = !link.dataset.search.includes(query);
    if (!entry.hidden) matches++;
  }
  for (const [i, group] of groups.entries()) {
    const found = group.querySelector('[data-index]:not([hidden])');
    group.hidden = Boolean(query && !found);
    if (query) group.open = Boolean(found);
    else if (expanded) group.open = expanded[i];
  }
  if (!query && expanded) {
    expanded = undefined;
    reveal(currentLink);
  }
  empty.hidden = matches > 0;
});

function updateVersions(entry) {
  const selected = new Set(versionInputs.filter(input => input.checked).map(input => input.value));
  for (const body of entry.querySelectorAll('[data-version]')) {
    const hidden = !selected.has(body.dataset.version);
    if (body.hidden === hidden) continue;
    body.hidden = hidden;
    for (const video of body.querySelectorAll('video')) {
      if (body.hidden) video.pause();
      else if (!video.hasAttribute('src')) video.src = video.dataset.src;
      else if (video.paused) video.play().catch(() => { /* Browser controls allow manual playback. */ });
    }
  }
  entry.querySelector('table').hidden = selected.size === 0;
  entry.querySelector('[data-no-versions]').hidden = selected.size !== 0;
}

versions.addEventListener('change', () => updateVersions(active.entry));
