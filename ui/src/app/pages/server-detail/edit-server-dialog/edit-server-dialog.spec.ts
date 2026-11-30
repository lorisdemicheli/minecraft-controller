import { ComponentFixture, TestBed } from '@angular/core/testing';
import { HttpTestingController } from '@angular/common/http/testing';
import { EditServerDialog } from './edit-server-dialog';
import { ServerInstanceDto } from '../../../core/api-client/model/server-instance-dto';
import { testProviders } from '../../../testing/providers';

const Types = ServerInstanceDto.TypeEnum;

describe('EditServerDialog', () => {
  let fixture: ComponentFixture<EditServerDialog>;
  let component: EditServerDialog;
  let http: HttpTestingController;

  function open(server: ServerInstanceDto) {
    fixture = TestBed.createComponent(EditServerDialog);
    fixture.componentRef.setInput('server', server);
    component = fixture.componentInstance;
    fixture.detectChanges();
  }

  beforeEach(async () => {
    await TestBed.configureTestingModule({ imports: [EditServerDialog], providers: testProviders() }).compileComponents();
    http = TestBed.inject(HttpTestingController);
  });

  const curseforge: ServerInstanceDto = {
    name: 'atm',
    type: Types.Curseforge,
    cpu: 2000,
    memory: 6144,
    eula: true,
    curseforgePageUrl: 'https://www.curseforge.com/minecraft/modpacks/all-the-mods-9',
  };

  it('starts from the saved configuration and cannot be saved unchanged', () => {
    open(curseforge);
    expect(component.cpu()).toBe(2000);
    expect(component.curseforgePageUrl()).toContain('all-the-mods-9');
    expect(component.changed()).toBe(false);
    expect(component.canSave()).toBe(false);
  });

  it('pins a CurseForge file and sends the whole configuration', () => {
    open(curseforge);
    component.advanced.update((a) => ({ ...a, curseforgeFileId: ' 5123456 ' }));
    expect(component.canSave()).toBe(true);

    component.save();
    const request = http.expectOne('http://api/servers/atm');
    expect(request.request.method).toBe('PUT');
    expect(request.request.body).toEqual({
      name: 'atm',
      type: Types.Curseforge,
      eula: true,
      cpu: 2000,
      memory: 6144,
      curseforgePageUrl: curseforge.curseforgePageUrl,
      curseforgeFileId: '5123456',
    });
    request.flush({ ...curseforge, curseforgeFileId: '5123456' });
  });

  it('refuses a wrong file id and keeps the server error next to the form', () => {
    open(curseforge);
    component.advanced.update((a) => ({ ...a, curseforgeFileId: 'abc' }));
    expect(component.canSave()).toBe(false);

    component.advanced.update((a) => ({ ...a, curseforgeFileId: '99' }));
    component.save();
    http.expectOne('http://api/servers/atm').flush({ message: 'Server not found' }, { status: 404, statusText: 'Not Found' });
    expect(component.saveError()).toBeTruthy();
    expect(component.saving()).toBe(false);
  });

  it('changes the version of a plain server', () => {
    open({ name: 'survival', type: Types.Vanilla, cpu: 1000, memory: 2048, eula: true, version: '1.21.1' });
    component.version.set('1.21.4');
    expect(component.canSave()).toBe(true);
    component.save();
    const request = http.expectOne('http://api/servers/survival');
    expect(request.request.body.version).toBe('1.21.4');
    request.flush({});
  });
});
