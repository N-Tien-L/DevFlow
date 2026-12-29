import { KeyboardSensor, PointerActivationConstraints, PointerSensor, type Sensors } from '@dnd-kit/dom';

/**
 * A card is picked up by its body or its handle. A mouse has to move first, so that a click still opens the task;
 * a finger has to rest first, so that a swipe still scrolls. The keyboard uses the handle.
 */
export const cardSensors: Sensors = [
  PointerSensor.configure({
    activatorElements: (source) => [source.element],
    activationConstraints: (event) => event.pointerType === 'touch'
      ? [new PointerActivationConstraints.Delay({ value: 250, tolerance: 5 })]
      : [new PointerActivationConstraints.Distance({ value: 5 })],
    preventActivation: (event) => event.target instanceof Element && event.target.closest('a, select, label, input') !== null,
  }),
  KeyboardSensor,
];
