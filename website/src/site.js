// Telemote website: small progressive enhancements. Every page works without this script.
// It never writes HTML (the CSP requires Trusted Types for script sinks), it only toggles
// attributes and classes.

(() => {
  const root = document.documentElement;
  root.classList.add('js');

  // Menus built on <details>: one open at a time; Escape, an outside click or a link closes them.
  const menus = Array.from(document.querySelectorAll('details[data-menu]'));
  menus.forEach((menu) => {
    menu.addEventListener('toggle', () => {
      if (menu.open) menus.forEach((other) => { if (other !== menu) other.open = false; });
    });
    menu.addEventListener('click', (event) => {
      if (event.target instanceof Element && event.target.closest('a')) menu.open = false;
    });
  });
  document.addEventListener('click', (event) => {
    menus.forEach((menu) => {
      if (menu.open && event.target instanceof Node && !menu.contains(event.target)) menu.open = false;
    });
  });
  document.addEventListener('keydown', (event) => {
    if (event.key !== 'Escape') return;
    const open = menus.find((menu) => menu.open);
    if (!open) return;
    open.open = false;
    const summary = open.querySelector('summary');
    if (summary) summary.focus();
  });

  // A hairline under the header once the page has scrolled.
  const header = document.querySelector('[data-header]');
  if (header) {
    const update = () => header.classList.toggle('is-scrolled', window.scrollY > 4);
    update();
    window.addEventListener('scroll', update, { passive: true });
  }

  // The 404 page holds its message in every language: show the one of the requested path.
  const variants = Array.from(document.querySelectorAll('[data-nf-lang]'));
  if (variants.length > 0) {
    const codes = ['__LANGUAGES__'];
    const first = window.location.pathname.split('/')[1] || '';
    const code = codes.includes(first) ? first : 'en';
    const shown = variants.find((variant) => variant.dataset.nfLang === code);
    if (shown) {
      variants.forEach((variant) => { variant.hidden = variant !== shown; });
      root.lang = code;
      root.dir = shown.dataset.dir || 'ltr';
      if (shown.dataset.title) document.title = shown.dataset.title;
    }
  }

  // Sections below the first screen fade in as they arrive (only when motion is welcome).
  const motionOk = window.matchMedia('(prefers-reduced-motion: no-preference)').matches;
  if (motionOk && 'IntersectionObserver' in window) {
    const observer = new IntersectionObserver(
      (entries) => {
        entries.forEach((entry) => {
          if (!entry.isIntersecting) return;
          entry.target.classList.add('is-visible');
          observer.unobserve(entry.target);
        });
      },
      { rootMargin: '0px 0px -6% 0px' },
    );
    const fold = window.innerHeight;
    document.querySelectorAll('[data-reveal]').forEach((element) => {
      if (element.getBoundingClientRect().top > fold) {
        element.classList.add('reveal');
        observer.observe(element);
      }
    });
  }
})();
