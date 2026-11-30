import { ChangeDetectionStrategy, Component, DestroyRef, computed, effect, inject, input, model, signal, untracked } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { HttpContext, HttpErrorResponse } from '@angular/common/http';
import { finalize } from 'rxjs';
import { FormsModule } from '@angular/forms';
import { INTEGRATIONSService } from '../core/api-client/api/integrations.service';
import { ModpackFile } from '../core/api-client/model/modpack-file';
import { ModpackMod } from '../core/api-client/model/modpack-mod';
import { ServerInstanceDto } from '../core/api-client/model/server-instance-dto';
import { SKIP_ERROR_NOTIFICATION, errorMessage } from '../core/interceptors/error-interceptor';
import { AdvancedOptions, advancedError, curseforgeSlug } from '../pages/server-list/server-validation';

/**
 * Release of the modpack (CurseForge: a list loaded from its page, the id is never typed) and
 * "Impostazioni avanzate" (filters, Modrinth version). Used by the creation wizard and by the
 * edit dialog.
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
    .mods { display: flex; flex-direction: column; gap: 8px; }
    .mods__tools { display: flex; gap: 8px; flex-wrap: wrap; align-items: center; }
    .mods__tools .input { flex: 1 1 200px; }
    .mods__list { list-style: none; margin: 0; padding: 0; border: 1px solid var(--border); border-radius: var(--radius); max-height: 420px; overflow-y: auto; }
    .mod { display: flex; align-items: center; gap: 12px; padding: 8px 12px; border-bottom: 1px solid var(--border); }
    .mod:last-child { border-bottom: 0; }
    .mod--removed .mod__text { opacity: 0.55; }
    .mod__logo { width: 40px; height: 40px; border-radius: 6px; object-fit: cover; flex: none; background: var(--surface); }
    .mod__text { flex: 1; min-width: 0; display: flex; flex-direction: column; }
    .mod__name { font-weight: 700; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
    .mod__meta { font-size: 0.85em; opacity: 0.75; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
  `,
  template: `
    @if (isCurseforge() && slug()) {
      <div class="field">
        <label for="cf-release">Versione del modpack</label>
        <select id="cf-release" class="input" [disabled]="!files() && !value().curseforgeFileId" [ngModel]="value().curseforgeFileId" (ngModelChange)="set('curseforgeFileId', $event)">
          @if (latestOption()) { <option value="">Ultima disponibile (verrà fissata alla creazione)</option> }
          @for (file of files() ?? []; track file.id) {
            <option [value]="'' + file.id">{{ label(file) }}</option>
          }
          @if (unlisted()) { <option [value]="value().curseforgeFileId">Versione attuale (non in elenco)</option> }
        </select>
        @if (loading()) {
          <span class="field__hint"><span class="spinner"></span> Carico le versioni…</span>
        } @else if (filesError(); as message) {
          <span class="field__error">{{ message }}</span>
          <div><button class="btn btn--sm" type="button" (click)="loadFiles()">Riprova</button></div>
        } @else {
          <span class="field__hint">Il server resta su questa versione finché non la cambi tu da Modifica.</span>
        }
      </div>
    }
    @if (visible()) {
      <details [open]="open()">
        <summary>Impostazioni avanzate</summary>
        <div class="body">
          @if (isCurseforge()) {
            <div class="field">
              <label for="adv-cf-match">Filtro sul nome del file</label>
              <input id="adv-cf-match" class="input mono" placeholder="per esempio Server" autocomplete="off"
                [ngModel]="value().curseforgeFilenameMatcher" (ngModelChange)="set('curseforgeFilenameMatcher', $event)" />
              <span class="field__hint">Sceglie il file della release che contiene questo testo (<code>CF_FILENAME_MATCHER</code>).</span>
            </div>
            <div class="field">
              <span class="label">Mod del modpack</span>
              @if (mods(); as list) {
                <div class="mods">
                  <div class="mods__tools">
                    <input class="input" type="search" placeholder="Cerca una mod" aria-label="Cerca una mod" autocomplete="off"
                      [ngModel]="search()" (ngModelChange)="search.set($event); shown.set(PAGE)" />
                    <button class="btn btn--sm" type="button" [class.btn--primary]="onlyRemoved()" (click)="onlyRemoved.set(!onlyRemoved()); shown.set(PAGE)">
                      Rimosse ({{ removedCount() }})
                    </button>
                  </div>
                  <ul class="mods__list">
                    @for (mod of visibleMods(); track mod.id) {
                      <li class="mod" [class.mod--removed]="isRemoved(mod)">
                        @if (mod.logoUrl) { <img class="mod__logo" [src]="mod.logoUrl" alt="" loading="lazy" width="40" height="40" /> }
                        @else { <span class="mod__logo"></span> }
                        <span class="mod__text">
                          <span class="mod__name">{{ mod.name }}</span>
                          <span class="mod__meta">{{ mod.authors?.length ? 'di ' + mod.authors!.join(', ') + ' · ' : '' }}{{ mod.summary }}</span>
                        </span>
                        @if (isRemoved(mod)) {
                          <button class="btn btn--sm" type="button" (click)="toggle(mod)">Ripristina</button>
                        } @else {
                          <button class="btn btn--sm" type="button" (click)="toggle(mod)">Rimuovi</button>
                        }
                      </li>
                    } @empty {
                      <li class="mod"><span class="mod__text">Nessuna mod trovata.</span></li>
                    }
                  </ul>
                  @if (hiddenCount() > 0) {
                    <div><button class="btn btn--sm" type="button" (click)="shown.set(shown() + PAGE)">Mostra altre ({{ hiddenCount() }})</button></div>
                  }
                  <span class="field__hint">Le mod rimosse non vengono installate sul server. Le mod solo client che danno problemi vanno rimosse anche dal tuo gioco.</span>
                </div>
              } @else if (modsLoading()) {
                <span class="field__hint"><span class="spinner"></span> Carico le mod del modpack…</span>
              } @else {
                @if (modsError(); as message) { <span class="field__error">{{ message }}</span> }
                <input id="adv-cf-exclude" class="input mono" placeholder="mod da escludere, separate da virgole" autocomplete="off"
                  [ngModel]="value().curseforgeExcludeMods" (ngModelChange)="set('curseforgeExcludeMods', $event)" />
                <span class="field__hint">L'elenco delle mod non è disponibile: puoi scrivere a mano i nomi delle mod da escludere.</span>
              }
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
  /** Offer "ultima disponibile": only when creating (an existing server always has a version). */
  readonly latestOption = input(true);

  readonly isCurseforge = computed(() => this.type() === ServerInstanceDto.TypeEnum.Curseforge);
  readonly isModrinth = computed(() => this.type() === ServerInstanceDto.TypeEnum.Modrinth);
  readonly visible = computed(() => this.isCurseforge() || this.isModrinth());
  readonly error = computed(() => advancedError(this.type(), this.value()));
  /** Open from the start when something is set, so that it is not hidden from who edits it. */
  readonly open = computed(() => {
    const { curseforgeFileId, ...others } = this.value();
    return Object.values(others).some((v) => v.trim() !== '');
  });

  readonly slug = computed(() => curseforgeSlug(this.curseforgePageUrl()));
  readonly files = signal<readonly ModpackFile[] | null>(null);
  readonly loading = signal(false);
  readonly filesError = signal<string | null>(null);
  /** The version the server already has, when it is older than the listed releases. */
  readonly unlisted = computed(() => {
    const id = this.value().curseforgeFileId.trim();
    return !!id && !!this.files() && !this.files()!.some((f) => String(f.id) === id);
  });

  // --- mods of the chosen release: the table that removes them from the server
  readonly PAGE = 50;
  readonly mods = signal<readonly ModpackMod[] | null>(null);
  readonly modsLoading = signal(false);
  readonly modsError = signal<string | null>(null);
  readonly search = signal('');
  readonly onlyRemoved = signal(false);
  readonly shown = signal(this.PAGE);

  /** The release whose mods are shown: the chosen one, or the one that "ultima" will pin. */
  readonly targetFileId = computed(() => {
    const chosen = this.value().curseforgeFileId.trim();
    if (chosen) return /^\d+$/.test(chosen) ? Number(chosen) : null;
    const list = this.files();
    return (list?.find((f) => f.releaseType === 'RELEASE') ?? list?.[0])?.id ?? null;
  });

  private excluded = computed(() =>
    this.value().curseforgeExcludeMods.split(/[\s,]+/).filter(Boolean).map((t) => t.toLowerCase()),
  );
  readonly removedCount = computed(() => this.mods()?.filter((m) => this.isRemoved(m)).length ?? 0);
  private matching = computed(() => {
    const text = this.search().trim().toLowerCase();
    return (this.mods() ?? []).filter(
      (m) =>
        (!this.onlyRemoved() || this.isRemoved(m)) &&
        (!text || (m.name ?? '').toLowerCase().includes(text) || (m.authors ?? []).some((a) => a.toLowerCase().includes(text))),
    );
  });
  readonly visibleMods = computed(() => this.matching().slice(0, this.shown()));
  readonly hiddenCount = computed(() => Math.max(0, this.matching().length - this.shown()));

  isRemoved(mod: ModpackMod): boolean {
    const tokens = this.excluded();
    return tokens.includes((mod.slug ?? '').toLowerCase()) || tokens.includes(String(mod.id));
  }

  /** Adds or takes out the mod from the list sent to the server. */
  toggle(mod: ModpackMod) {
    const own = [(mod.slug ?? '').toLowerCase(), String(mod.id)];
    const tokens = this.value().curseforgeExcludeMods.split(/[\s,]+/).filter(Boolean);
    const next = this.isRemoved(mod)
      ? tokens.filter((t) => !own.includes(t.toLowerCase()))
      : [...tokens, mod.slug || String(mod.id)];
    this.set('curseforgeExcludeMods', next.join(','));
  }

  loadMods(slug: string, fileId: number) {
    this.modsLoading.set(true);
    this.modsError.set(null);
    const context = new HttpContext().set(SKIP_ERROR_NOTIFICATION, true);
    this.integrations
      .listCurseForgeMods(slug, fileId, 'body', false, { context })
      .pipe(
        finalize(() => this.modsLoading.set(false)),
        takeUntilDestroyed(this.destroyRef),
      )
      .subscribe({
        next: (list) => this.mods.set(list),
        error: (err: HttpErrorResponse) => this.modsError.set(errorMessage(err)),
      });
  }

  constructor() {
    // another release (or modpack): the mods of the previous one are not valid any more
    effect(() => {
      const slug = this.slug();
      const fileId = this.targetFileId();
      untracked(() => {
        this.mods.set(null);
        this.modsError.set(null);
        this.search.set('');
        this.onlyRemoved.set(false);
        this.shown.set(this.PAGE);
        if (slug && fileId && this.isCurseforge()) this.loadMods(slug, fileId);
      });
    });

    // another modpack: the list of the previous one is not valid any more, load the new one
    effect(() => {
      const slug = this.slug();
      untracked(() => {
        this.files.set(null);
        this.filesError.set(null);
        if (slug && this.isCurseforge()) this.loadFiles();
      });
    });
  }

  loadFiles() {
    const slug = this.slug();
    if (!slug) return;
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
