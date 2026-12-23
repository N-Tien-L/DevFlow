type NavigationHistory = EventTarget & {
  currentEntry: { key: string };
  traverseTo: (key: string) => { finished: Promise<unknown> };
};

let blocksTraversal: (() => boolean) | undefined;

export function blocksSettingsTraversal() {
  return blocksTraversal?.() ?? false;
}

export function guardSettingsHistory(message: string) {
  const navigation = (window as Window & { navigation?: NavigationHistory }).navigation;
  if (!navigation) return () => {};

  let source: string | undefined;
  let restoring: string | undefined;
  function track(event: Event) {
    const change = event as Event & { navigationType: string; from: { key: string } };
    source = change.navigationType === "traverse" ? change.from.key : undefined;
  }
  blocksTraversal = () => {
    if (restoring) {
      if (navigation.currentEntry.key === restoring) {
        restoring = undefined;
        source = undefined;
      }
      return true;
    }
    const key = source;
    source = undefined;
    if (!key || window.confirm(message)) return false;
    restoring = key;
    // Return to the precise entry without replacing or appending history.
    navigation.traverseTo(key).finished.catch(() => {
      restoring = undefined;
      source = undefined;
      window.dispatchEvent(new Event("hashchange"));
    });
    return true;
  };

  navigation.addEventListener("currententrychange", track);
  return () => {
    navigation.removeEventListener("currententrychange", track);
    blocksTraversal = undefined;
  };
}
