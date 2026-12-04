const nav = document.querySelector('#catalog-nav');
const menu = document.querySelector('#menu-toggle');
const versions = document.querySelector('.versions-panel');
const sections = [...document.querySelectorAll('[data-route-section]')];
const routes = new Map(sections.flatMap(section => [
  [section.id, {section}],
  ...[...section.querySelectorAll('tbody tr[id]')].map(row => [row.id, {section, row}]),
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
  const {section, row} = routes.get(id);
  if (active?.row && active.row !== row) {
    for (const video of active.row.querySelectorAll('video')) {
      if (!video.paused) video.pause();
    }
    active.row.hidden = true;
  }
  if (active?.section) active.section.hidden = true;
  if (currentLink) currentLink.removeAttribute('aria-current');

  section.hidden = false;
  const overview = section.querySelector('[data-overview]');
  if (overview) {
    overview.hidden = Boolean(row);
    section.querySelector('.table-wrap').hidden = !row;
  }
  versions.hidden = !row;
  const heading = section.querySelector('h2');
  heading.textContent = row?.dataset.title ?? section.dataset.routeSection;
  document.title = `${heading.textContent} · Arcana 玩法实录`;
  if (row) row.hidden = false;
  currentLink = links.get(id);
  currentLink?.setAttribute('aria-current', 'page');
  reveal(currentLink);
  active = {section, row};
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

for (const input of document.querySelectorAll('#versions input')) {
  input.addEventListener('change', () => {
    for (const cell of document.querySelectorAll(`[data-version="${input.value}"]`)) cell.hidden = !input.checked;
  });
}
