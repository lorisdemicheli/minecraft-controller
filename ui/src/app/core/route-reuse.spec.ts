import { ActivatedRouteSnapshot, Route } from '@angular/router';
import { ParamAwareRouteReuseStrategy } from './route-reuse';

function snapshot(config: Route, params: Record<string, string> = {}): ActivatedRouteSnapshot {
  return { routeConfig: config, params } as unknown as ActivatedRouteSnapshot;
}

describe('ParamAwareRouteReuseStrategy', () => {
  const strategy = new ParamAwareRouteReuseStrategy();
  const detail: Route = { path: 'servers/:id' };
  const files: Route = { path: 'servers/:id/files' };

  it('reuses a route with the same parameters', () => {
    expect(strategy.shouldReuseRoute(snapshot(detail, { id: 'alpha' }), snapshot(detail, { id: 'alpha' }))).toBe(true);
  });

  it('builds a new component when only the server changes', () => {
    expect(strategy.shouldReuseRoute(snapshot(detail, { id: 'beta' }), snapshot(detail, { id: 'alpha' }))).toBe(false);
  });

  it('still tells different routes apart and reuses routes without parameters', () => {
    expect(strategy.shouldReuseRoute(snapshot(files, { id: 'alpha' }), snapshot(detail, { id: 'alpha' }))).toBe(false);
    const layout: Route = { path: '' };
    expect(strategy.shouldReuseRoute(snapshot(layout), snapshot(layout))).toBe(true);
  });
});
