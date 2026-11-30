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

  it('lists the releases of the modpack from its page address and fills the file id', () => {
    component.loadFiles();
    http.expectOne('http://api/integrations/curseforge/modpacks/all-the-mods-9/files').flush([
      { id: 12, displayName: 'ATM9-0.3.0', gameVersions: ['1.20.1', 'Forge'], fileDate: '2024-06-01T10:00:00Z', releaseType: 'BETA' },
      { id: 11, displayName: 'ATM9-0.2.0', gameVersions: ['1.20.1'], fileDate: '2024-05-01T10:00:00Z', releaseType: 'RELEASE' },
    ]);
    expect(component.files()?.length).toBe(2);
    expect(component.label(component.files()![0])).toContain('ATM9-0.3.0 · 1.20.1');
    expect(component.label(component.files()![0])).toContain('BETA');

    component.set('curseforgeFileId', '11');
    expect(component.value().curseforgeFileId).toBe('11');
    expect(component.unlisted()).toBe(false);
    component.set('curseforgeFileId', '999');
    expect(component.unlisted()).toBe(true); // typed by hand, kept
  });

  it('forgets the list when another modpack is chosen and shows a failure', () => {
    component.loadFiles();
    http.expectOne('http://api/integrations/curseforge/modpacks/all-the-mods-9/files').flush([{ id: 1 }]);
    fixture.componentRef.setInput('curseforgePageUrl', 'https://www.curseforge.com/minecraft/modpacks/other');
    fixture.detectChanges();
    expect(component.files()).toBeNull();

    component.loadFiles();
    http.expectOne('http://api/integrations/curseforge/modpacks/other/files').flush({ message: 'x' }, { status: 502, statusText: 'Bad Gateway' });
    expect(component.filesError()).toBeTruthy();
  });

  it('offers no list without a modpack page', () => {
    fixture.componentRef.setInput('curseforgePageUrl', null);
    fixture.detectChanges();
    expect(component.slug()).toBeNull();
    component.loadFiles();
    http.expectNone(() => true);
  });
});
