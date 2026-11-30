import { ChangeDetectionStrategy, Component, DestroyRef, computed, effect, inject, input, model, signal, untracked } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { HttpContext, HttpErrorResponse } from '@angular/common/http';
import { finalize } from 'rxjs';
import { FormsModule } from '@angular/forms';
import { INTEGRATIONSService } from '../core/api-client/api/integrations.service';
import { ModpackFile } from '../core/api-client/model/modpack-file';
import { ServerInstanceDto } from '../core/api-client/model/server-instance-dto';
import { SKIP_ERROR_NOTIFICATION, errorMessage } from '../core/interceptors/error-interceptor';
import { AdvancedOptions, advancedError, curseforgeSlug } from '../pages/server-list/server-validation';

/**
 * "Impostazioni avanzate" of the modpack types: the exact release to install (CurseForge file id,
 * Modrinth version) and a few filters. Shown only for the types that have some; used by the
 * creation wizard and by the edit dialog.
 */
@Component({
  selector: 'app-server-advanced',
  standalone: true,
  imports: [FormsModule],
  changeDetection: ChangeDetectionStrategy.OnPush,
  styles: `
    details { border: 1px solid var(--border); border-radius: var(--radius); background: var(--surface-2); }
    summary { cursor: pointer; padding: 12px 16px; font-weight: 700; }
    .body { display: flex; flex-direction: column; gap: 16px; padding: 4px 16px 16px; }
  `,
  template: `
    @if (visible()) {
      <details [open]="open()">
        <summary>Impostazioni avanzate</summary>
        <div class="body">
          @if (isCurseforge()) {
            @if (slug()) {
              <div class="field">
                <label for="adv-cf-release">Versione del modpack</label>
                @if (files(); as list) {
                  <select id="adv-cf-release" class="input" [ngModel]="value().curseforgeFileId" (ngModelChange)="set('curseforgeFileId', $event)">
                    <option value="">Ultima disponibile (automatico)</option>
                    @for (file of list; track file.id) {
                      <option [value]="'' + file.id">{{ label(file) }}</option>
                    }
                    @if (unlisted()) { <option [value]="value().curseforgeFileId">File {{ value().curseforgeFileId }} (non in elenco)</option> }
                  </select>
                  <span class="field__hint">L'elenco contiene le ultime {{ list.length }} release. Scegliendone una si compila l'ID qui sotto.</span>
                } @else {
                  <div>
                    <button class="btn btn--sm" type="button" [disabled]="loading()" (click)="loadFiles()">
                      @if (loading()) { <span class="spinner"></span> Caricamento… } @else { Scegli da un elenco di versioni }
                    </button>
                  </div>
                  @if (filesError(); as message) { <span class="field__error">{{ message }}</span> }
                }
              </div>
            }
            <div class="field">
              <label for="adv-cf-file">ID del file (versione precisa)</label>
              <input id="adv-cf-file" class="input mono" inputmode="numeric" placeholder="vuoto = ultima versione" autocomplete="off"
                [ngModel]="value().curseforgeFileId" (ngModelChange)="set('curseforgeFileId', $event)" />
              <span class="field__hint">È il numero in fondo all'indirizzo del file, per esempio …/files/<b>5123456</b>. Imposta <code>CF_FILE_ID</code>.</span>
            </div>
            <div class="field">
              <label for="adv-cf-match">Filtro sul nome del file</label>
              <input id="adv-cf-match" class="input mono" placeholder="per esempio Server" autocomplete="off"
                [ngModel]="value().curseforgeFilenameMatcher" (ngModelChange)="set('curseforgeFilenameMatcher', $event)" />
              <span class="field__hint">Sceglie il file della release che contiene questo testo (<code>CF_FILENAME_MATCHER</code>).</span>
            </div>
            <div class="field">
              <label for="adv-cf-exclude">Mod da escludere</label>
              <input id="adv-cf-exclude" class="input mono" placeholder="slug o ID, separati da virgole" autocomplete="off"
                [ngModel]="value().curseforgeExcludeMods" (ngModelChange)="set('curseforgeExcludeMods', $event)" />
              <span class="field__hint">Per le mod solo client che fanno crashare il server (<code>CF_EXCLUDE_MODS</code>).</span>
            </div>
            <div class="field">
              <label for="adv-cf-include">Mod da includere comunque</label>
              <input id="adv-cf-include" class="input mono" placeholder="slug o ID, separati da virgole" autocomplete="off"
                [ngModel]="value().curseforgeForceIncludeMods" (ngModelChange)="set('curseforgeForceIncludeMods', $event)" />
              <span class="field__hint"><code>CF_FORCE_INCLUDE_MODS</code></span>
            </div>
          }
          @if (isModrinth()) {
            <div class="field">
              <label for="adv-mr-version">Versione del modpack</label>
              <input id="adv-mr-version" class="input mono" placeholder="vuoto = ultima versione" autocomplete="off"
                [ngModel]="value().modrinthVersion" (ngModelChange)="set('modrinthVersion', $event)" />
              <span class="field__hint">ID o numero di versione su Modrinth (<code>MODRINTH_VERSION</code>).</span>
            </div>
          }
          @if (error(); as message) { <span class="field__error">{{ message }}</span> }
        </div>
      </details>
    }
  `,
})
export class ServerAdvanced {
  private integrations = inject(INTEGRATIONSService);
  private destroyRef = inject(DestroyRef);

  readonly type = input.required<ServerInstanceDto.TypeEnum>();
  /** Page of the CurseForge modpack: the releases are listed from it. */
  readonly curseforgePageUrl = input<string | null | undefined>(null);
  readonly value = model.required<AdvancedOptions>();

  readonly isCurseforge = computed(() => this.type() === ServerInstanceDto.TypeEnum.Curseforge);
  readonly isModrinth = computed(() => this.type() === ServerInstanceDto.TypeEnum.Modrinth);
  readonly visible = computed(() => this.isCurseforge() || this.isModrinth());
  readonly error = computed(() => advancedError(this.type(), this.value()));
  /** Open from the start when something is set, so that it is not hidden from who edits it. */
  readonly open = computed(() => Object.values(this.value()).some((v) => v.trim() !== ''));

  readonly slug = computed(() => curseforgeSlug(this.curseforgePageUrl()));
  readonly files = signal<readonly ModpackFile[] | null>(null);
  readonly loading = signal(false);
  readonly filesError = signal<string | null>(null);
  /** A file id typed by hand (or saved earlier) that is not among the listed releases. */
  readonly unlisted = computed(() => {
    const id = this.value().curseforgeFileId.trim();
    return !!id && !!this.files() && !this.files()!.some((f) => String(f.id) === id);
  });

  constructor() {
    // another modpack: the list of the previous one is not valid any more
    effect(() => {
      this.slug();
      untracked(() => {
        this.files.set(null);
        this.filesError.set(null);
      });
    });
  }

  loadFiles() {
    const slug = this.slug();
    if (!slug || this.loading()) return;
    this.loading.set(true);
    this.filesError.set(null);
    const context = new HttpContext().set(SKIP_ERROR_NOTIFICATION, true);
    this.integrations
      .listCurseForgeFiles(slug, 'body', false, { context })
      .pipe(
        finalize(() => this.loading.set(false)),
        takeUntilDestroyed(this.destroyRef),
      )
      .subscribe({
        next: (list) => this.files.set(list),
        error: (err: HttpErrorResponse) => this.filesError.set(errorMessage(err)),
      });
  }

  /** "ATM9-0.3.0 · 1.20.1 · 01/06/2024 · BETA" */
  label(file: ModpackFile): string {
    const minecraft = file.gameVersions?.filter((v) => /^\d+\.\d+/.test(v)).join(', ');
    const date = file.fileDate ? new Date(file.fileDate).toLocaleDateString('it-IT') : '';
    const kind = file.releaseType && file.releaseType !== 'RELEASE' ? file.releaseType : '';
    return [file.displayName || file.fileName, minecraft, date, kind].filter(Boolean).join(' · ');
  }

  set(field: keyof AdvancedOptions, text: string) {
    this.value.update((v) => ({ ...v, [field]: text }));
  }
}
