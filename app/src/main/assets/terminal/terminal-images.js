// Картинките в изхода на терминала (миниатюрите на Claude Code, kitty graphics).
//
// Приложението вади данните им от потока и ги дава с show / place / retire, а клетките им стават невидим текст
// (KittyPlaceholders.kt): неразделен интервал, U+E0001 и по един знак без ширина за реда, колоната и
// старшия байт на id-то; останалото от id-то е цветът на текста. Тук върху всяка такава клетка се
// рисува нейното парче от картинката. Местата не се помнят: клетките ги мести, превърта и трие
// xterm.js, а тук се четат наново при всяко негово рисуване.
(function () {
  'use strict';

  var MARKER = 0xe0001;
  // Началото на всяка клетка на картинка, като низ: за бърза проверка на цял ред.
  var CELL_START = String.fromCodePoint(0xa0, MARKER);
  // Маркираният текст идва от xterm.js с обикновени интервали вместо неразделни.
  var COPIED_CELL = /[\u00a0 ]\u{E0001}[\u{E0020}-\u{E007F}\u{E0100}-\u{E01EF}]*/gu;

  // Миниатюра на екран 3x е под толкова; до 4 страници живеят наведнъж и пълен размер би бил скъп.
  var MAX_BITMAP_SIDE = 512;

  // Толкова изтрити картинки чакат клетките им да излязат от екрана; колкото е и таванът на таб в приложението.
  var MAX_RETIRED = 24;

  var FRAME_FILL = '#2a2a2a';
  var FRAME_LINE = '#6a6a6a';

  // ---- Клетките ----

  function markIndex(codePoint) {
    return codePoint >= 0xe0100 ? codePoint - 0xe0100 : codePoint - 0xe0020 + 240;
  }

  /** Номерата на клетката ([ред, колона, старши байт], може и по-малко) или null за обикновен текст. */
  function marksOf(chars) {
    if (chars.indexOf(CELL_START) !== 0) return null;
    var marks = [];
    for (var i = CELL_START.length; i < chars.length; i += 2) marks.push(markIndex(chars.codePointAt(i)));
    return marks;
  }

  /** Цветът на клетката, в който програмата е кодирала id-то; цвят от палитрата е номерът му. */
  function colorId(cell) {
    return cell.isFgDefault() ? 0 : cell.getFgColor();
  }

  /**
   * Липсващите номера на клетката, по правилата на kitty: редът е като на лявата клетка [left] (null — няма
   * такава от същата картинка), колоната е следващата, а старшият байт — неговият, ако са съседни.
   */
  function completeMarks(marks, left) {
    var row = marks.length > 0 ? marks[0] : left ? left.row : 0;
    var next = left && left.row === row ? left : { col: -1, high: 0 };
    var col = marks.length > 1 ? marks[1] : next.col + 1;
    var high = marks.length > 2 ? marks[2] : 0;
    if (marks.length < 3 && next.col + 1 === col) high = next.high;
    return { row: row, col: col, high: high };
  }

  function locate(cell, left) {
    var marks = cell ? marksOf(cell.getChars()) : null;
    if (!marks) return null;
    var color = colorId(cell);
    var place = completeMarks(marks, left && left.color === color ? left : null);
    place.color = color;
    place.id = place.high * 0x1000000 + color;
    return place;
  }

  /** Видимите клетки, събрани по картинка и място: { id, x, y, cells: [[x, y]] }; x и y са началото ѝ. */
  function visibleGroups(term) {
    var buffer = term.buffer.active;
    var groups = new Map();
    for (var y = 0; y < term.rows; y++) {
      var line = buffer.getLine(buffer.viewportY + y);
      // Агентът върти spinner: редовете без картинка не се четат клетка по клетка.
      if (line && line.translateToString(false).indexOf(CELL_START) >= 0) collectRow(line, y, groups);
    }
    return Array.from(groups.values());
  }

  function collectRow(line, y, groups) {
    var place = null;
    for (var x = 0; x < line.length; x++) {
      place = locate(line.getCell(x), place);
      if (!place) continue;
      var group = { id: place.id, x: x - place.col, y: y - place.row, cells: [] };
      var key = [group.id, group.x, group.y].join();
      if (!groups.has(key)) groups.set(key, group);
      groups.get(key).cells.push([x, y]);
    }
  }

  // ---- Рисуването ----

  /** [size] е клетка в пиксели на canvas-а; [image] липсва, ако данните ги няма. */
  function drawGroup(g, size, group) {
    g.save();
    clipToCells(g, size, group.cells);
    var box = boxOf(size, group);
    if (!group.image) drawMissing(g, box);
    // Още се декодира: за няколко кадъра мястото е празно, вместо да мигне рамка.
    else if (group.image.bitmap) drawBitmap(g, box, group.image.bitmap);
    g.restore();
  }

  function clipToCells(g, size, cells) {
    g.beginPath();
    cells.forEach(function (cell) {
      var x = Math.round(cell[0] * size.w), y = Math.round(cell[1] * size.h);
      g.rect(x, y, Math.round((cell[0] + 1) * size.w) - x, Math.round((cell[1] + 1) * size.h) - y);
    });
    g.clip();
  }

  /** Мястото на цялата картинка; без казан размер — колкото са клетките ѝ на екрана. */
  function boxOf(size, group) {
    var shown = group.cells.reduce(function (most, cell) {
      return { cols: Math.max(most.cols, cell[0] - group.x + 1), rows: Math.max(most.rows, cell[1] - group.y + 1) };
    }, { cols: 0, rows: 0 });
    var cols = (group.image && group.image.cols) || shown.cols;
    var rows = (group.image && group.image.rows) || shown.rows;
    return { x: group.x * size.w, y: group.y * size.h, w: cols * size.w, h: rows * size.h };
  }

  /** Вписана със запазени пропорции, в средата. */
  function drawBitmap(g, box, bitmap) {
    var scale = Math.min(box.w / bitmap.width, box.h / bitmap.height);
    var w = bitmap.width * scale, h = bitmap.height * scale;
    g.drawImage(bitmap, box.x + (box.w - w) / 2, box.y + (box.h - h) / 2, w, h);
  }

  /** Данните ги няма (картинката е пратена, преди телефонът да се закачи): рамка с иконка. */
  function drawMissing(g, box) {
    var line = Math.max(1, Math.round(window.devicePixelRatio || 1));
    g.fillStyle = FRAME_FILL;
    g.fillRect(box.x, box.y, box.w, box.h);
    g.strokeStyle = FRAME_LINE;
    g.lineWidth = line;
    g.strokeRect(box.x + line / 2, box.y + line / 2, box.w - line, box.h - line);
    var side = Math.min(box.w, box.h) * 0.4;
    drawIcon(g, box.x + (box.w - side) / 2, box.y + (box.h - side) / 2, side);
  }

  /** Иконката „картинка“: слънце и планини в квадрат. */
  function drawIcon(g, x, y, side) {
    g.strokeRect(x, y, side, side);
    g.fillStyle = FRAME_LINE;
    g.beginPath();
    g.arc(x + side * 0.3, y + side * 0.3, side * 0.1, 0, 2 * Math.PI);
    g.fill();
    g.beginPath();
    [[0.1, 0.9], [0.4, 0.5], [0.55, 0.7], [0.7, 0.55], [0.9, 0.9]].forEach(function (point) {
      g.lineTo(x + side * point[0], y + side * point[1]);
    });
    g.fill();
  }

  /** PNG-то от [b64], смалено до MAX_BITMAP_SIDE; размерът му е в първите байтове. */
  function decode(b64) {
    var bin = atob(b64);
    var bytes = new Uint8Array(bin.length);
    for (var i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
    var header = new DataView(bytes.buffer);
    var w = header.getUint32(16), h = header.getUint32(20);
    var scale = Math.min(1, MAX_BITMAP_SIDE / Math.max(w, h));
    return createImageBitmap(new Blob([bytes], { type: 'image/png' }), {
      resizeWidth: Math.max(1, Math.round(w * scale)),
      resizeHeight: Math.max(1, Math.round(h * scale)),
      resizeQuality: 'high',
    });
  }

  function pngOf(bitmap) {
    var canvas = document.createElement('canvas');
    canvas.width = bitmap.width;
    canvas.height = bitmap.height;
    canvas.getContext('2d').drawImage(bitmap, 0, 0);
    return canvas.toDataURL('image/png').split(',')[1];
  }

  // ---- Картинките на един терминал ----

  /** [screenElement] дава елемента на xterm.js с клетките; canvas-ът е в него и се мести с него. */
  function TerminalImages(term, screenElement) {
    this.term = term;
    this.screenElement = screenElement;
    // id → { b64, bitmap, cols, rows }; кои са, решава приложението (TerminalImages.kt).
    this.images = new Map();
    this.canvas = document.createElement('canvas');
    this.canvas.className = 'terminal-images';
    this.canvas.width = this.canvas.height = 0;
    this.decoding = Promise.resolve();
    // onRender идва в същия кадър, в който xterm.js е сменил редовете: картинката не изостава от тях.
    term.onRender(this.draw.bind(this));
  }

  /** [image] е { b64, cols, rows }. */
  TerminalImages.prototype.show = function (id, image) {
    this.free(id);
    this.images.set(id, image);
    var self = this;
    // Една по една: пълният размер е в паметта, докато се декодира.
    this.decoding = this.decoding.then(function () { return self.load(image); }).catch(function (e) {
      console.log('terminal image not decoded, error_type: ' + e.name);
      if (self.images.get(id) === image) self.free(id);
      self.draw();
    });
  };

  TerminalImages.prototype.get = function (id) {
    return this.images.get(id);
  };

  /**
   * Картинката в клетката { col, row } на буфера като PNG (base64); празно — данните ѝ ги няма, null — там няма
   * картинка или още се декодира. PNG-то е ново, за да не се декодира чуждото извън sandbox-а на страницата.
   */
  TerminalImages.prototype.at = function (cell) {
    var line = this.term.buffer.active.getLine(cell.row);
    var place = null;
    for (var x = 0; line && x <= cell.col; x++) place = locate(line.getCell(x), place);
    if (!place) return null;
    var image = this.images.get(place.id);
    if (!image) return '';
    return image.bitmap ? pngOf(image.bitmap) : null;
  };

  TerminalImages.prototype.place = function (id, cols, rows) {
    var image = this.images.get(id);
    if (!image) return;
    image.cols = cols;
    image.rows = rows;
    this.draw();
  };

  /**
   * Програмата изтри [image]. Тя остава, докато клетките ѝ са на екрана: при пречертаване новите може да са чак в
   * следващия изход и дотогава на мястото ѝ би мигнала рамка. Междувременно id-то може да е на нова картинка.
   */
  TerminalImages.prototype.retire = function (id, image) {
    if (!image || this.images.get(id) !== image) return;
    image.retired = true;
    this.draw();
  };

  TerminalImages.prototype.freeRetired = function (groups) {
    var shown = new Set(groups.map(function (group) { return group.id; }));
    var retired = Array.from(this.images.keys()).filter(function (id) { return this.images.get(id).retired; }, this);
    retired.forEach(function (id, i) {
      if (!shown.has(id) || i < retired.length - MAX_RETIRED) this.free(id);
    }, this);
  };

  TerminalImages.prototype.load = async function (image) {
    if (!image.b64) return;
    var b64 = image.b64;
    image.b64 = null;
    var bitmap = await decode(b64);
    if (image.dropped) {
      bitmap.close();
      return;
    }
    image.bitmap = bitmap;
    this.draw();
  };

  TerminalImages.prototype.free = function (id) {
    var image = this.images.get(id);
    if (!image) return;
    this.images.delete(id);
    image.dropped = true;
    // Чакащото декодиране държи записа, но не бива да държи и данните му.
    image.b64 = null;
    if (image.bitmap) image.bitmap.close();
  };

  TerminalImages.prototype.draw = function () {
    var screen = this.screenElement();
    var groups = screen ? visibleGroups(this.term) : [];
    this.freeRetired(groups);
    if (groups.length === 0) {
      // Без картинки на екрана canvas-ът не държи памет.
      if (this.canvas.width) this.canvas.width = this.canvas.height = 0;
      return;
    }
    this.coverScreen(screen);
    var g = this.canvas.getContext('2d');
    g.imageSmoothingQuality = 'high';
    var size = { w: this.canvas.width / this.term.cols, h: this.canvas.height / this.term.rows };
    groups.forEach(function (group) {
      group.image = this.images.get(group.id);
      drawGroup(g, size, group);
    }, this);
  };

  /** Празен canvas точно върху екрана на xterm.js. */
  TerminalImages.prototype.coverScreen = function (screen) {
    var canvas = this.canvas;
    if (canvas.parentNode !== screen) screen.appendChild(canvas);
    var dpr = window.devicePixelRatio || 1;
    var rect = screen.getBoundingClientRect();
    var w = Math.round(rect.width * dpr), h = Math.round(rect.height * dpr);
    if (canvas.width === w && canvas.height === h) {
      canvas.getContext('2d').clearRect(0, 0, w, h);
      return;
    }
    canvas.width = w;
    canvas.height = h;
    canvas.style.width = rect.width + 'px';
    canvas.style.height = rect.height + 'px';
  };

  /** Текстът без клетките на картинки: те са празно място, а не знаци за копиране. */
  TerminalImages.plainText = function (text) {
    return text.split('\n').map(function (line) {
      var plain = line.replace(COPIED_CELL, ' ');
      return plain === line ? line : plain.trimEnd();
    }).join('\n');
  };

  /** Знаците на една клетка; клетка на картинка е интервал. */
  TerminalImages.cellText = function (chars) {
    return marksOf(chars) ? ' ' : chars;
  };

  window.TerminalImages = TerminalImages;
})();
