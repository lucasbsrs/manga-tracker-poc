import { Component, input, output } from '@angular/core';

export const libraryStatuses = [
  ['READING', 'Lendo'], ['PLANNED', 'Planejado'], ['COMPLETED', 'Concluído'],
  ['PAUSED', 'Pausado'], ['DROPPED', 'Abandonado'],
];

export const historyLabels: Record<string, string> = {
  NOT_STARTED: 'Ainda não importado', PENDING: 'Aguardando importação', RUNNING: 'Importando histórico',
  COMPLETED: 'Histórico importado', PARTIAL: 'Histórico parcial', FAILED: 'Falha na importação',
};

@Component({
  selector: 'app-pager',
  template: `
    <nav class="pager" aria-label="Paginação">
      <button type="button" [disabled]="busy() || page() <= 0" (click)="change.emit(page() - 1)">Anterior</button>
      <span>Página {{ page() + 1 }}</span>
      <button type="button" [disabled]="busy() || !hasMore()" (click)="change.emit(page() + 1)">Próxima</button>
    </nav>`,
})
export class Pager {
  readonly page = input.required<number>();
  readonly hasMore = input.required<boolean>();
  readonly busy = input(false);
  readonly change = output<number>();
}
