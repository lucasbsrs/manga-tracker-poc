import { TestBed } from '@angular/core/testing';
import { afterEach, describe, expect, it } from 'vitest';
import { Pager } from './ui';

describe('Pager', () => {
  afterEach(() => TestBed.resetTestingModule());

  it('moves between pages and respects boundaries and loading', async () => {
    const fixture = TestBed.createComponent(Pager);
    const pageChanges: number[] = [];
    fixture.componentInstance.change.subscribe(page => pageChanges.push(page));
    const host: HTMLElement = fixture.nativeElement;
    fixture.componentRef.setInput('page', 0);
    fixture.componentRef.setInput('hasMore', true);
    await fixture.whenStable();
    const [previous, next] = host.querySelectorAll('button');
    expect(previous.disabled).toBe(true);
    next.click();
    expect(pageChanges).toEqual([1]);

    fixture.componentRef.setInput('page', 1);
    fixture.componentRef.setInput('hasMore', false);
    await fixture.whenStable();
    expect(next.disabled).toBe(true);
    previous.click();
    expect(pageChanges).toEqual([1, 0]);

    fixture.componentRef.setInput('busy', true);
    await fixture.whenStable();
    expect(previous.disabled).toBe(true);
  });
});
