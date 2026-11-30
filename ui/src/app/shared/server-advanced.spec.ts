import { ComponentFixture, TestBed } from '@angular/core/testing';
import { HttpTestingController } from '@angular/common/http/testing';
import { ServerAdvanced } from './server-advanced';
import { ServerInstanceDto } from '../core/api-client/model/server-instance-dto';
import { NO_ADVANCED } from '../pages/server-list/server-validation';
import { testProviders } from '../testing/providers';

describe('ServerAdvanced', () => {
  let fixture: ComponentFixture<ServerAdvanced>;
  let component: ServerAdvanced;
  let http: HttpTestingController;
  const page = 'https://www.curseforge.com/minecraft/modpacks/all-the-mods-9';

  beforeEach(async () => {
    await TestBed.configureTestingModule({ imports: [ServerAdvanced], providers: testProviders() }).compileComponents();
    http = TestBed.inject(HttpTestingController);
    fixture = TestBed.createComponent(ServerAdvanced);
    fixture.componentRef.setInput('type', ServerInstanceDto.TypeEnum.Curseforge);
    fixture.componentRef.setInput('curseforgePageUrl', page);
    fixture.componentRef.setInput('value', NO_ADVANCED);
    component = fixture.componentInstance;
    fixture.detectChanges();
  });

  const url = 'http://api/integrations/curseforge/modpacks/all-the-mods-9/files';

  it('loads the releases of the modpack by itself and lets you pick one (the id is never typed)', () => {
    http.expectOne(url).flush([
      { id: 12, displayName: 'ATM9-0.3.0', gameVersions: ['1.20.1', 'Forge'], fileDate: '2024-06-01T10:00:00Z', releaseType: 'BETA' },
      { id: 11, displayName: 'ATM9-0.2.0', gameVersions: ['1.20.1'], fileDate: '2024-05-01T10:00:00Z', releaseType: 'RELEASE' },
    ]);
    fixture.detectChanges();
    expect(component.files()?.length).toBe(2);
    expect(component.label(component.files()![0])).toContain('ATM9-0.3.0 · 1.20.1');
    expect(component.label(component.files()![0])).toContain('BETA');
    expect(fixture.nativeElement.querySelector('#adv-cf-file')).toBeNull(); // no manual id field

    component.set('curseforgeFileId', '11');
    expect(component.value().curseforgeFileId).toBe('11');
    expect(component.unlisted()).toBe(false);
    component.set('curseforgeFileId', '999');
    expect(component.unlisted()).toBe(true); // the version the server already has, kept
  });

  it('loads the list of another modpack when it changes and shows a failure', () => {
    http.expectOne(url).flush([{ id: 1 }]);
    fixture.componentRef.setInput('curseforgePageUrl', 'https://www.curseforge.com/minecraft/modpacks/other');
    fixture.detectChanges();
    expect(component.files()).toBeNull();
    http.expectOne('http://api/integrations/curseforge/modpacks/other/files').flush({ message: 'x' }, { status: 502, statusText: 'Bad Gateway' });
    expect(component.filesError()).toBeTruthy();
  });

  it('offers no list without a modpack page', () => {
    http.expectOne(url).flush([]); // the one of the initial page
    fixture.componentRef.setInput('curseforgePageUrl', null);
    fixture.detectChanges();
    expect(component.slug()).toBeNull();
    component.loadFiles();
    http.expectNone(url);
  });

  describe('mod table', () => {
    const modsUrl = (id: number) => `${url}/${id}/mods`;
    const releases = [
      { id: 12, displayName: 'ATM9-0.3.0', releaseType: 'BETA', gameVersions: ['1.20.1'] },
      { id: 11, displayName: 'ATM9-0.2.0', releaseType: 'RELEASE', gameVersions: ['1.20.1'] },
    ];
    const mods = [
      { id: 100, slug: 'alpha', name: 'Alpha', authors: ['bob'], logoUrl: 'https://x/a.png' },
      { id: 200, slug: 'zeta', name: 'Zeta', authors: [] },
    ];

    it('shows the mods of the release that "ultima" will pin, by name, without ids', () => {
      http.expectOne(url).flush(releases);
      fixture.detectChanges();
      http.expectOne(modsUrl(11)).flush(mods); // newest RELEASE, not the beta
      fixture.detectChanges();
      const text = fixture.nativeElement.textContent as string;
      expect(text).toContain('Alpha');
      expect(text).toContain('Zeta');
      expect(fixture.nativeElement.querySelector('#adv-cf-exclude')).toBeNull();
      expect(text).not.toContain('100');
    });

    it('reloads the mods when another release is chosen', () => {
      http.expectOne(url).flush(releases);
      fixture.detectChanges();
      http.expectOne(modsUrl(11)).flush(mods);
      component.set('curseforgeFileId', '12');
      fixture.detectChanges();
      http.expectOne(modsUrl(12)).flush([mods[0]]);
      expect(component.mods()?.length).toBe(1);
    });

    it('removes and restores a mod through the exclude list, keeping what was there', () => {
      component.set('curseforgeExcludeMods', 'other-mod');
      http.expectOne(url).flush(releases);
      fixture.detectChanges();
      http.expectOne(modsUrl(11)).flush(mods);
      component.toggle(mods[0]);
      expect(component.value().curseforgeExcludeMods).toBe('other-mod,alpha');
      expect(component.isRemoved(mods[0])).toBe(true);
      expect(component.removedCount()).toBe(1);
      component.toggle(mods[0]);
      expect(component.value().curseforgeExcludeMods).toBe('other-mod');
      // a mod excluded by id (typed earlier) is recognised too
      component.set('curseforgeExcludeMods', '200');
      expect(component.isRemoved(mods[1])).toBe(true);
      component.toggle(mods[1]);
      expect(component.value().curseforgeExcludeMods).toBe('');
    });

    it('searches by name and filters the removed ones', () => {
      http.expectOne(url).flush(releases);
      fixture.detectChanges();
      http.expectOne(modsUrl(11)).flush(mods);
      component.search.set('alp');
      expect(component.visibleMods().map((m) => m.name)).toEqual(['Alpha']);
      component.search.set('');
      component.toggle(mods[1]);
      component.onlyRemoved.set(true);
      expect(component.visibleMods().map((m) => m.name)).toEqual(['Zeta']);
    });

    it('falls back to the typed list when the mods cannot be read', () => {
      http.expectOne(url).flush(releases);
      fixture.detectChanges();
      http.expectOne(modsUrl(11)).flush({ message: 'x' }, { status: 409, statusText: 'Conflict' });
      fixture.detectChanges();
      expect(component.modsError()).toBeTruthy();
      expect(fixture.nativeElement.querySelector('#adv-cf-exclude')).not.toBeNull();
    });
  });
});
