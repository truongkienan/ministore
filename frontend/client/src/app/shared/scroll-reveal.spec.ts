import { Component } from '@angular/core';
import { DOCUMENT } from '@angular/common';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { ScrollReveal } from './scroll-reveal';

/**
 * The scroll-reveal fade — TASK-206.
 *
 * WHAT THIS SPEC IS REALLY FOR. The directive exists because
 * `.ftco-animate { opacity: 0; visibility: hidden }` shipped with nothing to
 * take it back off, leaving fourteen elements across nine pages invisible. The
 * assertions below are about not doing that again, which means they are mostly
 * about the FAILURE paths:
 *
 *   - `ftco-reveal-active` goes on <html> only when there is an observer to act
 *     on it, because that class is what arms the hidden rule.
 *   - With no IntersectionObserver the element is revealed IMMEDIATELY rather
 *     than left waiting for a scroll that will never be reported.
 *   - The observer is disconnected on destroy, or a route change leaks one per
 *     visit.
 *
 * jsdom HAS NO IntersectionObserver, which is convenient and also the trap:
 * without stubbing one, every test here would exercise the fallback and the
 * observing path would be entirely uncovered while reading as green. So the
 * stub is installed explicitly and the fallback is tested by removing it.
 */
@Component({
  imports: [ScrollReveal],
  template: `
    <div class="ftco-animate" data-testid="target">Content that must become visible</div>
    <div class="untouched">No reveal class here</div>
  `,
})
class Host {}

interface Observed {
  readonly callback: IntersectionObserverCallback;
  readonly targets: Element[];
  readonly unobserved: Element[];
  disconnected: boolean;
}

describe('ScrollReveal', () => {
  let fixture: ComponentFixture<Host>;
  let dom: HTMLElement;
  let observers: Observed[];
  let original: typeof IntersectionObserver | undefined;

  /**
   * A stub standing in for the browser's. It records what it was asked to
   * observe and hands back the callback, so a test can decide an element has
   * come into view without any scrolling or layout.
   */
  function installObserver(): void {
    observers = [];

    class Stub {
      private readonly record: Observed;

      constructor(callback: IntersectionObserverCallback) {
        this.record = { callback, targets: [], unobserved: [], disconnected: false };
        observers.push(this.record);
      }

      observe(target: Element): void {
        this.record.targets.push(target);
      }

      unobserve(target: Element): void {
        this.record.unobserved.push(target);
      }

      disconnect(): void {
        this.record.disconnected = true;
      }

      takeRecords(): IntersectionObserverEntry[] {
        return [];
      }
    }

    (globalThis as unknown as Record<string, unknown>)['IntersectionObserver'] = Stub;
  }

  function intersect(target: Element, isIntersecting = true): void {
    const record = observers.find((candidate) => candidate.targets.includes(target));
    record?.callback(
      [{ target, isIntersecting } as unknown as IntersectionObserverEntry],
      {} as IntersectionObserver,
    );
    fixture.detectChanges();
  }

  function render(): void {
    fixture = TestBed.createComponent(Host);
    fixture.detectChanges();
    dom = fixture.nativeElement as HTMLElement;
  }

  function target(): HTMLElement {
    return dom.querySelector<HTMLElement>('[data-testid="target"]')!;
  }

  function html(): HTMLElement {
    return TestBed.inject(DOCUMENT).documentElement;
  }

  beforeEach(() => {
    original = (globalThis as unknown as Record<string, unknown>)['IntersectionObserver'] as
      | typeof IntersectionObserver
      | undefined;
    installObserver();
    TestBed.configureTestingModule({});
  });

  afterEach(() => {
    // The class is global, so a leak here would make the NEXT spec's fixture
    // start with the hidden rule armed.
    html().classList.remove('ftco-reveal-active');

    if (original === undefined) {
      delete (globalThis as unknown as Record<string, unknown>)['IntersectionObserver'];
    } else {
      (globalThis as unknown as Record<string, unknown>)['IntersectionObserver'] = original;
    }

    TestBed.resetTestingModule();
  });

  // ===================================================================
  //  Attachment
  // ===================================================================

  /**
   * THE SELECTOR IS THE CLASS, so fourteen existing call sites needed no edit.
   * If this stopped matching, every one of them would silently go back to being
   * hidden — the directive is what arms the rule AND what disarms it.
   */
  it('attaches to any element carrying the class, with no attribute', () => {
    render();

    expect(observers.length).toBe(1);
    expect(observers[0].targets).toEqual([target()]);
  });

  it('leaves elements without the class alone', () => {
    render();

    const untouched = dom.querySelector('.untouched')!;
    expect(observers.some((record) => record.targets.includes(untouched))).toBe(false);
  });

  // ===================================================================
  //  Revealing
  // ===================================================================

  it('adds the revealed class when the element comes into view', () => {
    render();

    expect(target().classList.contains('ftco-animated')).toBe(false);

    intersect(target());

    expect(target().classList.contains('ftco-animated')).toBe(true);
  });

  it('does nothing while the element is still out of view', () => {
    render();

    intersect(target(), false);

    expect(target().classList.contains('ftco-animated')).toBe(false);
  });

  /**
   * ONCE REVEALED, STOP WATCHING. The template faded elements in on the way
   * down and never faded them back out; re-hiding something the reader has
   * already read would be worse than no effect at all.
   */
  it('stops observing an element it has revealed', () => {
    render();

    intersect(target());

    expect(observers[0].unobserved).toEqual([target()]);
  });

  // ===================================================================
  //  The part that makes the original defect impossible
  // ===================================================================

  /**
   * THE HIDDEN RULE IS SCOPED TO `html.ftco-reveal-active`, SO THIS CLASS IS
   * WHAT ARMS IT — and the directive adds it only once it holds an observer and
   * can therefore take it off again.
   *
   * This is the single most important assertion in the file. If the class were
   * added by an app initializer, or by CSS, or unconditionally, then anything
   * that stopped the reveal would hide the page's content — which is exactly
   * what shipped.
   */
  it('marks the document only when it can actually reveal', () => {
    expect(html().classList.contains('ftco-reveal-active')).toBe(false);

    render();

    expect(html().classList.contains('ftco-reveal-active')).toBe(true);
  });

  /**
   * NO OBSERVER MEANS REVEAL NOW, AND LEAVE THE DOCUMENT UNMARKED.
   *
   * Both halves matter and they are belt and braces for each other: the
   * element gets `ftco-animated` so the revealed rule would match, AND the
   * document is never marked so the hidden rule cannot match in the first
   * place. Either alone would keep the content visible.
   */
  it('reveals immediately and arms nothing when there is no IntersectionObserver', () => {
    delete (globalThis as unknown as Record<string, unknown>)['IntersectionObserver'];

    render();

    expect(target().classList.contains('ftco-animated')).toBe(true);
    expect(html().classList.contains('ftco-reveal-active')).toBe(false);
    expect(observers.length).toBe(0);
  });

  // ===================================================================
  //  Teardown
  // ===================================================================

  /**
   * An observer that outlives its component holds a reference to a detached
   * element, and a storefront visitor navigating seven pages would leave seven
   * behind.
   */
  it('disconnects the observer when the component is destroyed', () => {
    render();

    expect(observers[0].disconnected).toBe(false);

    fixture.destroy();

    expect(observers[0].disconnected).toBe(true);
  });
});
