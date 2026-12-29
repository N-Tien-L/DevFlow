// jsdom has no ResizeObserver, and @dnd-kit/dom needs one as soon as it is imported.
if (typeof window !== 'undefined' && !('ResizeObserver' in globalThis)) {
  class ResizeObserverStub {
    observe() {}
    unobserve() {}
    disconnect() {}
  }
  Object.assign(globalThis, { ResizeObserver: ResizeObserverStub });
  Object.assign(window, { ResizeObserver: ResizeObserverStub });
}
