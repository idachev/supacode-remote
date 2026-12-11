// Търсене, което търпи грешки при писане (пренесено от Android `FuzzyMatch.kt`): липсваща,
// излишна или сменена буква и две разменени съседни букви. Търсеното може да е където и да е
// в името. Две грешки в кратка дума намират почти всичко, затова `sessionRows` показва само
// най-близките: с повече грешки търси едва ако с по-малко няма нищо.

const MIN_FUZZY_LENGTH = 4;
const MAX_ERRORS = 2;

/** Най-много търпимите грешки: от 4 букви нагоре — две; по-кратко се търси точно. */
export function allowedErrors(query) {
  return query.length >= MIN_FUZZY_LENGTH ? MAX_ERRORS : 0;
}

/** Има ли в `text` парче, което се различава от `query` с най-много `maxErrors` грешки. */
export function fuzzyMatches(text, query, maxErrors) {
  const q = String(query).toLowerCase();
  const t = String(text ?? '').toLowerCase();
  if (t.includes(q)) return true;
  return maxErrors > 0 && bestDistance([...t], [...q]) <= maxErrors;
}

/**
 * Най-малкото разстояние между `q` и парче от `t` (Sellers, с размяна на съседни букви като при
 * Damerau). Началото в `t` е без цена; краят е най-малкото в последния ред.
 */
function bestDistance(t, q) {
  const m = q.length;
  let prev2 = new Array(m + 1).fill(0);
  let prev = Array.from({ length: m + 1 }, (_, i) => i);
  let best = prev[m];
  for (let j = 1; j <= t.length; j++) {
    const cur = nextRow({ t, q, j, prev, prev2 });
    best = Math.min(best, cur[m]);
    prev2 = prev;
    prev = cur;
  }
  return best;
}

/** Редът за буква `j` от `t`: замяна, вмъкване, изтриване и размяна на две съседни букви. */
function nextRow({ t, q, j, prev, prev2 }) {
  const cur = new Array(q.length + 1).fill(0);
  for (let i = 1; i <= q.length; i++) {
    const cost = q[i - 1] === t[j - 1] ? 0 : 1;
    const swapped = i > 1 && j > 1 && q[i - 1] === t[j - 2] && q[i - 2] === t[j - 1];
    const d = Math.min(prev[i] + 1, cur[i - 1] + 1, prev[i - 1] + cost);
    cur[i] = swapped ? Math.min(d, prev2[i - 2] + 1) : d;
  }
  return cur;
}
