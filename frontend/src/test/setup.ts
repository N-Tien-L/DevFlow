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

// Nor does it have PointerEvent. A mouse event with the number of the pointer is enough for the tests.
if (typeof window !== 'undefined' && !('PointerEvent' in globalThis)) {
  class PointerEventStub extends MouseEvent {
    readonly pointerId: number;
    constructor(type: string, init: PointerEventInit = {}) {
      super(type, init);
      this.pointerId = init.pointerId ?? 0;
    }
  }
  Object.assign(globalThis, { PointerEvent: PointerEventStub });
}
