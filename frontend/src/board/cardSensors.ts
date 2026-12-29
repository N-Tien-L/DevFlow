import { Accessibility, Feedback, KeyboardSensor, PointerActivationConstraints, PointerSensor, defaultPreset, type Sensors } from '@dnd-kit/dom';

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

/** The card itself follows the pointer and stands at its new place at once; the board marks that place. */
export const cardFeedback = [Feedback.configure({ feedback: 'move', dropAnimation: null })];

/** The library would read out internal IDs in English. The board says itself what is lifted, where it is and where it lands. */
export const dragPlugins = defaultPreset.plugins.map((plugin) => plugin === Accessibility
  ? Accessibility.configure({ announcements: { dragstart: () => undefined, dragover: () => undefined, dragend: () => undefined } })
  : plugin);
