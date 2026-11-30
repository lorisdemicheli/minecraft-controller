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
});
