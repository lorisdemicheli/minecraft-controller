import { ChangeDetectionStrategy, Component, DestroyRef, OnInit, computed, inject, input, output, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { HttpContext, HttpErrorResponse } from '@angular/common/http';
import { MatIconModule } from '@angular/material/icon';
import { finalize } from 'rxjs';
import { SERVERService } from '../../../core/api-client/api/server.service';
import { ServerInstanceDto } from '../../../core/api-client/model/server-instance-dto';
import { formatCpu, formatMemory } from '../../../core/format';
import { SKIP_ERROR_NOTIFICATION, errorMessage } from '../../../core/interceptors/error-interceptor';
import { BackdropClose } from '../../../shared/backdrop-close';
import { ServerAdvanced } from '../../../shared/server-advanced';
import {
  advancedError,
  advancedFromDto,
  advancedToDto,
  resourcesError,
  sourceError,
} from '../../server-list/server-validation';

const Types = ServerInstanceDto.TypeEnum;

/**
 * Changes an existing server: resources, game version or modpack (and its exact release). Name and
 * type stay as they are. A running server restarts to apply the change.
 */
@Component({
  selector: 'app-edit-server-dialog',
  standalone: true,
  imports: [FormsModule, MatIconModule, BackdropClose, ServerAdvanced],
  changeDetection: ChangeDetectionStrategy.OnPush,
  styleUrl: '../../../shared/slider.scss',
  host: { '(document:keydown.escape)': 'close()' },
  templateUrl: './edit-server-dialog.html',
})
export class EditServerDialog implements OnInit {
  private serverApi = inject(SERVERService);
  private destroyRef = inject(DestroyRef);

  /** The server as it is now (the dialog edits a copy). */
  readonly server = input.required<ServerInstanceDto>();
  readonly running = input(false);
  readonly closed = output<void>();
  readonly saved = output<ServerInstanceDto>();

  readonly TypeEnum = Types;
  readonly CPU = { min: 200, max: 4000, step: 200 };
  readonly MEMORY = { min: 512, max: 16384, step: 256 };

  readonly cpu = signal(0);
  readonly memory = signal(0);
  readonly version = signal('');
  readonly modrinthProjectId = signal('');
  readonly curseforgePageUrl = signal('');
  readonly advanced = signal(advancedFromDto({}));

  readonly saving = signal(false);
  readonly saveError = signal<string | null>(null);

  readonly type = computed(() => this.server().type ?? Types.Vanilla);
  readonly resourceError = computed(() => resourcesError(this.cpu(), this.memory()));
  /** Problem of the main source field (the advanced options show their own). */
  readonly sourceProblem = computed(() =>
    sourceError(this.type(), {
      version: this.version(),
      modrinthProjectId: this.modrinthProjectId().trim(),
      curseforgePageUrl: this.curseforgePageUrl().trim(),
    }),
  );
  readonly advancedProblem = computed(() => advancedError(this.type(), this.advanced()));
  readonly changed = computed(() => {
    const s = this.server();
    return (
      this.cpu() !== s.cpu ||
      this.memory() !== s.memory ||
      JSON.stringify(this.payload()) !== JSON.stringify(this.payload(s))
    );
  });
  readonly canSave = computed(() => !this.saving() && !this.resourceError() && !this.sourceProblem() && !this.advancedProblem() && this.changed());

  readonly formatCpu = formatCpu;
  readonly formatMemory = formatMemory;

  ngOnInit() {
    const s = this.server();
    this.cpu.set(s.cpu ?? this.CPU.min);
    this.memory.set(s.memory ?? this.MEMORY.min);
    this.version.set(s.version ?? '');
    this.modrinthProjectId.set(s.modrinthProjectId ?? '');
    this.curseforgePageUrl.set(s.curseforgePageUrl ?? '');
    this.advanced.set(advancedFromDto(s));
  }

  /** Source fields of the server's own type, in the shape of the API. */
  private payload(from?: ServerInstanceDto): Partial<ServerInstanceDto> {
    const type = this.type();
    const advanced = from ? advancedFromDto(from) : this.advanced();
    const source =
      type === Types.Modrinth
        ? { modrinthProjectId: (from ? from.modrinthProjectId ?? '' : this.modrinthProjectId()).trim() }
        : type === Types.Curseforge
          ? { curseforgePageUrl: (from ? from.curseforgePageUrl ?? '' : this.curseforgePageUrl()).trim() }
          : { version: (from ? from.version ?? '' : this.version()).trim() };
    return { ...source, ...advancedToDto(type, advanced) };
  }

  fill(value: number, range: { min: number; max: number }): string {
    return `${((value - range.min) / (range.max - range.min)) * 100}%`;
  }

  close() {
    if (!this.saving()) this.closed.emit();
  }

  save() {
    if (!this.canSave()) return;
    const current = this.server();
    const name = current.name ?? '';
    // the whole configuration is replaced: start from the current one, so nothing is lost
    const dto: ServerInstanceDto = {
      name,
      type: current.type,
      eula: current.eula ?? true,
      cpu: this.cpu(),
      memory: this.memory(),
      ...this.payload(),
    };
    this.saving.set(true);
    this.saveError.set(null);
    const context = new HttpContext().set(SKIP_ERROR_NOTIFICATION, true);
    this.serverApi
      .updateServer(name, dto, 'body', false, { context })
      .pipe(
        finalize(() => this.saving.set(false)),
        takeUntilDestroyed(this.destroyRef),
      )
      .subscribe({
        next: (updated) => this.saved.emit(updated),
        error: (err: HttpErrorResponse) => this.saveError.set(errorMessage(err)),
      });
  }
}
