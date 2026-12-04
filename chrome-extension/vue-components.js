// Runs in the inspected page on an explicitly authorized development site.
if (!globalThis.redebugVueComponentListener) {
  globalThis.redebugVueComponentListener = true;
  document.addEventListener('redebug:vue-component-request', event => {
    let element = event.target;
    const components = [];
    while (element instanceof Element) {
      let instance = element.__vueParentComponent || element.__vue__;
      if (instance) {
        const visited = new Set();
        while (instance && !visited.has(instance) && visited.size < 12) {
          visited.add(instance);
          const options = instance.type || instance.$options;
          const file = options?.__file;
          if (typeof file === 'string' && /\.vue(?:[?#]|$)/i.test(file)) {
            components.push({url: file.split(/[?#]/, 1)[0].slice(0, 512)});
          }
          instance = instance.parent || instance.$parent;
        }
        break;
      }
      element = element.parentElement;
    }
    event.target.dispatchEvent(new CustomEvent('redebug:vue-component-result', {
      detail: JSON.stringify(components)
    }));
  }, true);
}
