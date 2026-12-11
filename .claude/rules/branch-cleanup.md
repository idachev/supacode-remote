# Слетите branch-ове и worktree-та се чистят навреме (2026-12-05)

Важи за всеки, който работи тук с Claude Code, и без личните настройки на собственика.
Worktree-тата на агентите пълнят диска.

## Base и дълготрайни branch-ове

- Base е `master` (на `origin`). „Слят“ значи слят в `origin/master`.
- Не се трият никога: `master`, текущият checkout, `captain-run-*`, `captain-base-*`.

## Кога

- Worktree за тест или проверка: щом проверката свърши.
- Твоят branch и неговият worktree: веднага след сливането в `master` и push-а.
- В края на captain run (неговият `cleanup-run.py`) и преди handoff.
- Останалото от други сесии: в началото на сесия или когато в `.claude/worktrees` има над ~10
  worktree-та.

## Какво

- Локални branch-ове от `git branch --merged origin/master`: `git branch -d` от главния checkout,
  никога `-D`.
- Чисти worktree-та под `.claude/worktrees/`, чийто HEAD е в `origin/master` (или са detached с HEAD
  в remote branch): `git worktree remove`, никога `--force`; първо worktree-то, после branch-ът му,
  накрая `git worktree prune`.

## Никога

- Неслята или непушната работа; worktree с промени.
- Worktree с непроследени или игнорирани файлове, освен папките, които билдът прави наново
  (`node_modules`, `build`, `.gradle`, `.kotlin`): `git worktree remove` трие игнорираните без
  предупреждение. Провери с
  `git --no-optional-locks status --porcelain --ignored --untracked-files=all` (така не се пипа
  index-ът на друга сесия), а останалото изброй на собственика (тук напр. `scripts/deploy-apk.local`
  и `tmp/`).
- Worktree, в който работи процес (`command lsof -d cwd`).
- **Чист и слят не значи неизползван:** нов worktree на пишеща сесия стои на върха на `master` и
  изглежда слят. Затова чуждите, сменени в последните 24 часа, само се изброяват.
- Заключени worktree-та (Supacode заключва своите) и тези извън `.claude/worktrees` само се изброяват,
  с размера им.
- В captain run важи неговото R10: чуждото отива в `queue.md`.

## Доклад

Един ред: `branches −N, worktrees −M, X GB freed` (`command du -sh .claude/worktrees` преди и след),
после всичко оставено, с причината.
