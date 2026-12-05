/**
 * Machine-readable catalog of all 24 Report Studio element types.
 *
 * Used by `npm run generate:schema` to emit `schemas/element-catalog.json`,
 * consumed by MCP Resources (`report-studio://guide/element-catalog`), CLI, and
 * future Phase 4 browser AI chat so AI agents never guess property names.
 *
 * Typed as `Record<ElementType, ElementCatalogEntry>` so adding a new element
 * type to `ReportElement` is a compile-time error until it is documented here.
 */
import { ELEMENT_TYPES, type ElementType } from '../../types/elementTypes'

export interface ElementPropertyDoc {
  type: string
  description: string
  enum?: readonly string[]
  default?: unknown
}

export interface ElementCatalogEntry {
  type: ElementType
  category:
    | 'text'
    | 'data'
    | 'repeating'
    | 'table'
    | 'media'
    | 'form'
    | 'japanese'
    | 'auto'
    | 'tenant'
  description: string
  defaultSize: { width: number; height: number }
  required: readonly string[]
  properties: Record<string, ElementPropertyDoc>
  minimalExample: Record<string, unknown>
}

const ELEMENT_CATALOG_MAP: Record<ElementType, Omit<ElementCatalogEntry, 'type'>> = {
  text: {
    category: 'text',
    description: 'Static text or {{token}} interpolated text block.',
    defaultSize: { width: 60, height: 10 },
    required: ['content'],
    properties: {
      content: { type: 'string', description: 'Text content; supports {{dataKey.field}} tokens.' },
      style: { type: 'TextStyle', description: 'Font, color, alignment, padding, writingMode.' },
      furigana: { type: 'string', description: 'Ruby furigana text displayed above content.' },
      furiganaScale: { type: 'number', description: 'Furigana font scale ratio.', default: 0.5 },
    },
    minimalExample: { type: 'text', x: 15, y: 12, width: 80, height: 10, content: '御請求書', style: { fontSize: 18, fontWeight: 'bold' } },
  },
  dataField: {
    category: 'data',
    description: 'Formatted single data value bound via 2-level fieldKey (dataKey.fieldKey).',
    defaultSize: { width: 50, height: 8 },
    required: ['fieldKey'],
    properties: {
      fieldKey: { type: 'string', description: '2-level binding key (e.g. "customer.name" or "total").' },
      label: { type: 'string', description: 'Optional display label.' },
      format: { type: 'CalculationFormat', description: '{ type: "currency_jpy"|"comma"|"yyyy年MM月dd日"|"wareki_full"|..., decimalPlaces?, customPattern? }' },
      fallbackText: { type: 'string', description: 'Fallback text when value is missing/null.' },
      style: { type: 'TextStyle', description: 'Text styling.' },
    },
    minimalExample: { type: 'dataField', x: 15, y: 28, width: 60, height: 8, fieldKey: 'customer.name', style: { fontSize: 11 } },
  },
  chart: {
    category: 'data',
    description: 'Bar, line, pie, or donut chart bound to an array data source.',
    defaultSize: { width: 90, height: 60 },
    required: ['chartType'],
    properties: {
      chartType: { type: 'string', description: 'Chart type.', enum: ['bar', 'line', 'pie', 'donut'] },
      dataBinding: { type: 'string', description: 'Array dataKey in data object.' },
      title: { type: 'string', description: 'Chart title.' },
      xAxisKey: { type: 'string', description: 'Category key on each datum.', default: 'name' },
      yAxisKeys: { type: 'string[]', description: 'One or more numeric series keys.' },
      colors: { type: 'string[]', description: 'Hex color palette.' },
      showLegend: { type: 'boolean', description: 'Show legend.', default: true },
      showGrid: { type: 'boolean', description: 'Show grid lines.', default: true },
    },
    minimalExample: { type: 'chart', x: 15, y: 40, width: 90, height: 60, chartType: 'bar', dataBinding: 'monthlySales', xAxisKey: 'month', yAxisKeys: ['amount'] },
  },
  repeatingBand: {
    category: 'repeating',
    description: 'Detail-row table band repeating over an array dataSource with optional header/footer totals.',
    defaultSize: { width: 180, height: 80 },
    required: ['dataSource', 'itemHeight', 'fields'],
    properties: {
      dataSource: { type: 'string', description: 'Array key in data object (e.g. "items").' },
      itemHeight: { type: 'number', description: 'Height per row in mm.' },
      fields: { type: 'RepeatingBandField[]', description: 'Columns: [{ key, label, width, align?, format? }].' },
      showHeader: { type: 'boolean', description: 'Render column headers.', default: true },
      showFooter: { type: 'boolean', description: 'Render totals footer.', default: false },
      totals: { type: 'RepeatingBandTotal[]', description: '[{ fieldKey, formula: "sum"|"count"|"avg"|"min"|"max", label? }].' },
      pageBreak: { type: 'string', description: 'Page break mode.', enum: ['none', 'before', 'after'], default: 'none' },
      maxItems: { type: 'number', description: 'Max rows (0 = unlimited).', default: 0 },
      oddRowColor: { type: 'string', description: 'Odd row fill color.' },
      evenRowColor: { type: 'string', description: 'Even row fill color.' },
      borderColor: { type: 'string', description: 'Outer border color.' },
      borderWidth: { type: 'number', description: 'Outer border width (mm).' },
      wrapText: { type: 'boolean', description: 'Wrap text in cells.', default: false },
      footerLayout: { type: 'string', description: 'Footer position.', enum: ['compact', 'fixed'], default: 'fixed' },
      style: { type: 'TextStyle', description: 'Body row text style.' },
      headerStyle: { type: 'TextStyle', description: 'Header row text style.' },
    },
    minimalExample: {
      type: 'repeatingBand',
      x: 15,
      y: 70,
      width: 180,
      height: 80,
      dataSource: 'items',
      itemHeight: 8,
      showHeader: true,
      showFooter: false,
      totals: [],
      pageBreak: 'none',
      maxItems: 0,
      oddRowColor: '#ffffff',
      evenRowColor: '#f8fafc',
      borderColor: '#334155',
      borderWidth: 0.3,
      fields: [{ key: 'name', label: '品名', width: 100 }, { key: 'amount', label: '金額', width: 80, align: 'right' }],
    },
  },
  repeatingList: {
    category: 'repeating',
    description: 'Card/label repeating list in vertical, horizontal, or multi-column grid layout.',
    defaultSize: { width: 180, height: 90 },
    required: ['dataSource', 'layout', 'itemWidth', 'itemHeight', 'fields'],
    properties: {
      dataSource: { type: 'string', description: 'Array key in data object.' },
      layout: { type: 'string', description: 'Card flow.', enum: ['vertical', 'horizontal', 'grid'] },
      gridColumns: { type: 'number', description: 'Columns when layout="grid".', default: 2 },
      itemWidth: { type: 'number', description: 'Card width (mm).' },
      itemHeight: { type: 'number', description: 'Card height (mm).' },
      gap: { type: 'number', description: 'Gap between cards (mm).', default: 4 },
      fields: { type: 'RepeatingListField[]', description: '[{ key, x, y, width, height, label?, isLabel?, style? }].' },
      maxItems: { type: 'number', description: 'Max items (0 = unlimited).', default: 0 },
      pageBreak: { type: 'string', description: 'Page break mode.', enum: ['none', 'before', 'after'], default: 'none' },
      borderColor: { type: 'string', description: 'Card border color.' },
      borderWidth: { type: 'number', description: 'Card border width (mm).' },
    },
    minimalExample: {
      type: 'repeatingList',
      x: 15,
      y: 40,
      width: 180,
      height: 80,
      dataSource: 'cards',
      layout: 'grid',
      gridColumns: 2,
      itemWidth: 85,
      itemHeight: 35,
      gap: 4,
      maxItems: 0,
      pageBreak: 'none',
      fields: [{ key: 'title', x: 4, y: 4, width: 75, height: 8 }],
    },
  },
  formTable: {
    category: 'table',
    description: 'Japanese form-grade grid table supporting fixed layouts, cell merging (colspan/rowspan), and optional dataSource expansion.',
    defaultSize: { width: 180, height: 60 },
    required: ['columns', 'rows', 'borderColor', 'borderWidth'],
    properties: {
      columns: { type: 'FormTableColumn[]', description: '[{ id, width, align?, style? }] (width >= 3mm).' },
      rows: { type: 'FormTableRow[]', description: '[{ id, role: "header"|"body"|"footer", height, cells: FormTableCell[] }]. cells.length must equal columns.length.' },
      dataSource: { type: 'string', description: 'Optional array key to expand body rows.' },
      maxItems: { type: 'number', description: 'Max expanded rows (0 = unlimited).', default: 0 },
      borderColor: { type: 'string', description: 'Grid border color.' },
      borderWidth: { type: 'number', description: 'Grid border width (mm).' },
      headerStyle: { type: 'TextStyle', description: 'Default style for header rows.' },
      bodyStyle: { type: 'TextStyle', description: 'Default style for body/footer rows.' },
      oddRowColor: { type: 'string', description: 'Odd body row fill.' },
      evenRowColor: { type: 'string', description: 'Even body row fill.' },
    },
    minimalExample: {
      type: 'formTable',
      x: 15,
      y: 50,
      width: 120,
      height: 20,
      borderColor: '#334155',
      borderWidth: 0.3,
      columns: [{ id: 'c1', width: 40 }, { id: 'c2', width: 80 }],
      rows: [
        {
          id: 'r1',
          role: 'body',
          height: 10,
          cells: [
            { id: 'cell1', type: 'label', text: '氏名' },
            { id: 'cell2', type: 'dataField', fieldKey: 'customer.name' },
          ],
        },
      ],
    },
  },
  shape: {
    category: 'media',
    description: 'Vector rectangle, circle, or line.',
    defaultSize: { width: 40, height: 20 },
    required: ['shape'],
    properties: {
      shape: { type: 'string', description: 'Primitive shape.', enum: ['rectangle', 'circle', 'line'] },
      fill: { type: 'string', description: 'Fill hex color or transparent.' },
      stroke: { type: 'string', description: 'Stroke hex color.' },
      strokeWidth: { type: 'number', description: 'Stroke width (mm).' },
      borderRadius: { type: 'number', description: 'Corner radius for rectangle (mm).' },
      strokeDash: { type: 'string', description: 'Dash pattern.', enum: ['solid', 'dashed', 'dotted'] },
    },
    minimalExample: { type: 'shape', x: 15, y: 15, width: 60, height: 20, shape: 'rectangle', stroke: '#334155', strokeWidth: 0.4 },
  },
  image: {
    category: 'media',
    description: 'Static or base64 data-URI image.',
    defaultSize: { width: 40, height: 30 },
    required: ['src', 'alt', 'objectFit'],
    properties: {
      src: { type: 'string', description: 'Image URL or data:image/... URI.' },
      alt: { type: 'string', description: 'Alt text.' },
      objectFit: { type: 'string', description: 'Resize mode.', enum: ['contain', 'cover', 'fill', 'none'] },
      opacity: { type: 'number', description: 'Opacity 0..1.' },
    },
    minimalExample: { type: 'image', x: 15, y: 15, width: 35, height: 20, src: '', alt: 'Logo', objectFit: 'contain' },
  },
  barcode: {
    category: 'media',
    description: 'QR code or 1D barcode (code128, code39, jan13); supports {{token}} in value.',
    defaultSize: { width: 25, height: 25 },
    required: ['kind', 'value'],
    properties: {
      kind: { type: 'string', description: 'Barcode symbology.', enum: ['qr', 'code128', 'code39', 'jan13'] },
      value: { type: 'string', description: 'Encoded string (supports {{token}}).' },
      errorCorrection: { type: 'string', description: 'QR error correction.', enum: ['L', 'M', 'Q', 'H'], default: 'M' },
      darkColor: { type: 'string', description: 'Module color.' },
      lightColor: { type: 'string', description: 'Background color.' },
      showText: { type: 'boolean', description: 'Show human-readable text under 1D barcode.' },
    },
    minimalExample: { type: 'barcode', x: 165, y: 15, width: 25, height: 25, kind: 'qr', value: '{{invoice.number}}' },
  },
  manualEntry: {
    category: 'form',
    description: 'Handwriting / fill-in box (line, box, character grid, or none) with optional furigana band.',
    defaultSize: { width: 60, height: 12 },
    required: ['label', 'labelPosition', 'displayMode', 'lineColor'],
    properties: {
      label: { type: 'string', description: 'Field label.' },
      labelPosition: { type: 'string', description: 'Label placement.', enum: ['top', 'left', 'none'] },
      displayMode: { type: 'string', description: 'Entry guide style.', enum: ['line', 'box', 'grid', 'none'] },
      lineColor: { type: 'string', description: 'Guide stroke hex color.' },
      gridCount: { type: 'number', description: 'Number of character boxes when displayMode="grid".' },
      placeholder: { type: 'string', description: 'Placeholder text.' },
      furiganaEnabled: { type: 'boolean', description: 'Render furigana sub-band.' },
      furiganaDataSource: { type: 'string', description: 'Binding key for furigana value.' },
      style: { type: 'TextStyle', description: 'Text style.' },
    },
    minimalExample: { type: 'manualEntry', x: 15, y: 50, width: 70, height: 12, label: '氏名', labelPosition: 'left', displayMode: 'box', lineColor: '#334155', style: {} },
  },
  checkbox: {
    category: 'form',
    description: 'Checkable box with optional label and dataSource binding.',
    defaultSize: { width: 35, height: 7 },
    required: ['checked', 'checkmark', 'label'],
    properties: {
      checked: { type: 'boolean', description: 'Static checked state.' },
      checkmark: { type: 'string', description: 'Check symbol.', enum: ['✓', '×', '●'] },
      label: { type: 'string', description: 'Adjacent label text.' },
      labelPosition: { type: 'string', description: 'Label side.', enum: ['left', 'right', 'top', 'bottom'], default: 'right' },
      dataSource: { type: 'string', description: 'Binding key: non-empty renders checked.' },
      style: { type: 'TextStyle', description: 'Label text style.' },
    },
    minimalExample: { type: 'checkbox', x: 15, y: 65, width: 35, height: 7, checked: false, checkmark: '✓', label: '同意する' },
  },
  eraSelect: {
    category: 'japanese',
    description: 'Japanese era circle-selector (明・大・昭・平・令) bound to dataSource.',
    defaultSize: { width: 30, height: 8 },
    required: [],
    properties: {
      dataSource: { type: 'string', description: 'Binding key resolving to selected era.' },
      layout: { type: 'string', description: 'Arrangement.', enum: ['column', 'row', 'grid-2col'], default: 'row' },
      eras: { type: 'string[]', description: 'Era labels.', default: ['明', '大', '昭', '平', '令'] },
    },
    minimalExample: { type: 'eraSelect', x: 15, y: 75, width: 35, height: 8, layout: 'row' },
  },
  hanko: {
    category: 'japanese',
    description: 'Japanese seal/stamp mark (circle or rectangle, vertical or horizontal text).',
    defaultSize: { width: 12, height: 12 },
    required: ['text', 'shape', 'borderColor', 'textColor', 'fontSize', 'writingMode', 'doubleBorder'],
    properties: {
      text: { type: 'string', description: 'Seal text (e.g. surname).' },
      shape: { type: 'string', description: 'Seal outline.', enum: ['circle', 'rectangle'] },
      borderColor: { type: 'string', description: 'Border color (e.g. "#cc0000").' },
      textColor: { type: 'string', description: 'Text color.' },
      fontSize: { type: 'number', description: 'Font size in mm.' },
      writingMode: { type: 'string', description: 'Text orientation.', enum: ['vertical-rl', 'horizontal-tb'] },
      doubleBorder: { type: 'boolean', description: 'Double outer ring.' },
      binding: { type: 'string', description: 'Optional fieldKey for dynamic text.' },
    },
    minimalExample: { type: 'hanko', x: 175, y: 20, width: 12, height: 12, text: '印', shape: 'circle', borderColor: '#cc0000', textColor: '#cc0000', fontSize: 4, writingMode: 'vertical-rl', doubleBorder: false },
  },
  approvalStampRow: {
    category: 'japanese',
    description: 'Horizontal approval stamp box row (稟議・承認印欄).',
    defaultSize: { width: 60, height: 22 },
    required: ['cells', 'labelPosition', 'borderColor', 'borderWidth', 'cellHeight'],
    properties: {
      cells: { type: 'ApprovalStampCell[]', description: '[{ role, width, stampSrc? }].' },
      labelPosition: { type: 'string', description: 'Role label position.', enum: ['top', 'bottom'] },
      borderColor: { type: 'string', description: 'Box border color.' },
      borderWidth: { type: 'number', description: 'Box border width (mm).' },
      cellHeight: { type: 'number', description: 'Stamp area height (mm).' },
    },
    minimalExample: { type: 'approvalStampRow', x: 130, y: 20, width: 60, height: 22, labelPosition: 'top', borderColor: '#334155', borderWidth: 0.3, cellHeight: 16, cells: [{ role: '承認', width: 20 }, { role: '確認', width: 20 }, { role: '担当', width: 20 }] },
  },
  revenueStamp: {
    category: 'japanese',
    description: 'Japanese revenue stamp placeholder box (収入印紙欄).',
    defaultSize: { width: 22, height: 26 },
    required: ['borderColor', 'borderWidth', 'showLabel', 'showCancellationGuide'],
    properties: {
      amount: { type: 'string', description: 'Optional stamp denomination note.' },
      borderColor: { type: 'string', description: 'Border color.' },
      borderWidth: { type: 'number', description: 'Border width (mm).' },
      showLabel: { type: 'boolean', description: 'Show "収入印紙" label.' },
      showCancellationGuide: { type: 'boolean', description: 'Show 割印 cancellation guide.' },
    },
    minimalExample: { type: 'revenueStamp', x: 15, y: 220, width: 22, height: 26, borderColor: '#334155', borderWidth: 0.3, showLabel: true, showCancellationGuide: true },
  },
  pageNumber: {
    category: 'auto',
    description: 'Automatic current/total page number field.',
    defaultSize: { width: 30, height: 6 },
    required: ['format'],
    properties: {
      format: {
        type: 'string',
        description: 'Built-in format template or "custom".',
        enum: ['{{page}}', '{{page}} / {{pages}}', '{{page}}/{{pages}}', 'Page {{page}} of {{pages}}', '{{page}}ページ', 'custom'],
      },
      customFormat: { type: 'string', description: 'Used when format="custom".' },
      style: { type: 'TextStyle', description: 'Text style.' },
    },
    minimalExample: { type: 'pageNumber', x: 165, y: 280, width: 30, height: 6, format: '{{page}} / {{pages}}', style: { fontSize: 9, textAlign: 'right' } },
  },
  currentDate: {
    category: 'auto',
    description: 'Automatic print/render date.',
    defaultSize: { width: 45, height: 7 },
    required: ['format'],
    properties: {
      format: {
        type: 'string',
        description: 'Date format preset or "custom".',
        enum: ['yyyy/MM/dd', 'yyyy年MM月dd日', 'yyyy-MM-dd', 'MM/dd/yyyy', 'wareki_full', 'wareki_short', 'yyyy年MM月dd日 (ddd)', 'custom'],
      },
      customFormat: { type: 'string', description: 'Used when format="custom".' },
      style: { type: 'TextStyle', description: 'Text style.' },
    },
    minimalExample: { type: 'currentDate', x: 150, y: 12, width: 45, height: 7, format: 'yyyy年MM月dd日', style: { fontSize: 9, textAlign: 'right' } },
  },
  divider: {
    category: 'media',
    description: 'Horizontal or vertical separator rule.',
    defaultSize: { width: 180, height: 1 },
    required: ['direction', 'color', 'thickness', 'dashStyle'],
    properties: {
      direction: { type: 'string', description: 'Rule orientation.', enum: ['horizontal', 'vertical'] },
      color: { type: 'string', description: 'Line color.' },
      thickness: { type: 'number', description: 'Stroke thickness (mm).' },
      dashStyle: { type: 'string', description: 'Line style.', enum: ['solid', 'dashed', 'dotted'] },
    },
    minimalExample: { type: 'divider', x: 15, y: 25, width: 180, height: 1, direction: 'horizontal', color: '#334155', thickness: 0.4, dashStyle: 'solid' },
  },
  tenantCompanyName: {
    category: 'tenant',
    description: 'Organization company name resolved from TenantInfo.',
    defaultSize: { width: 70, height: 8 },
    required: [],
    properties: {
      fallback: { type: 'string', description: 'Fallback text when TenantInfo is unset.' },
      style: { type: 'TextStyle', description: 'Text style.' },
    },
    minimalExample: { type: 'tenantCompanyName', x: 125, y: 25, width: 70, height: 8, style: { fontSize: 11, fontWeight: 'bold' } },
  },
  tenantAddress: {
    category: 'tenant',
    description: 'Organization address resolved from TenantInfo.',
    defaultSize: { width: 70, height: 12 },
    required: [],
    properties: {
      displayMode: { type: 'string', description: 'Single or multi-line address formatting.', enum: ['single', 'multiLine'], default: 'multiLine' },
      fallback: { type: 'string', description: 'Fallback text when unset.' },
      style: { type: 'TextStyle', description: 'Text style.' },
    },
    minimalExample: { type: 'tenantAddress', x: 125, y: 34, width: 70, height: 12, displayMode: 'multiLine', style: { fontSize: 9 } },
  },
  tenantPhone: {
    category: 'tenant',
    description: 'Organization phone number resolved from TenantInfo.',
    defaultSize: { width: 55, height: 6 },
    required: [],
    properties: {
      fallback: { type: 'string', description: 'Fallback text when unset.' },
      style: { type: 'TextStyle', description: 'Text style.' },
    },
    minimalExample: { type: 'tenantPhone', x: 125, y: 47, width: 55, height: 6, style: { fontSize: 9 } },
  },
  tenantRepresentative: {
    category: 'tenant',
    description: 'Organization representative name resolved from TenantInfo.',
    defaultSize: { width: 60, height: 7 },
    required: [],
    properties: {
      fallback: { type: 'string', description: 'Fallback text when unset.' },
      style: { type: 'TextStyle', description: 'Text style.' },
    },
    minimalExample: { type: 'tenantRepresentative', x: 125, y: 54, width: 60, height: 7, style: { fontSize: 9 } },
  },
  tenantLogo: {
    category: 'tenant',
    description: 'Organization logo image resolved from TenantInfo.logoBase64.',
    defaultSize: { width: 30, height: 15 },
    required: ['objectFit'],
    properties: {
      objectFit: { type: 'string', description: 'Resize mode.', enum: ['contain', 'cover', 'fill', 'none'], default: 'contain' },
      opacity: { type: 'number', description: 'Opacity 0..1.' },
    },
    minimalExample: { type: 'tenantLogo', x: 155, y: 12, width: 35, height: 12, objectFit: 'contain' },
  },
  tenantCustom: {
    category: 'tenant',
    description: 'Custom organization field resolved from TenantInfo.custom[fieldKey].',
    defaultSize: { width: 60, height: 7 },
    required: ['fieldKey'],
    properties: {
      fieldKey: { type: 'string', description: 'Key in TenantInfo.custom (e.g. "invoiceRegistrationNo").' },
      fallback: { type: 'string', description: 'Fallback text when unset.' },
      style: { type: 'TextStyle', description: 'Text style.' },
    },
    minimalExample: { type: 'tenantCustom', x: 125, y: 62, width: 65, height: 7, fieldKey: 'invoiceRegistrationNo', style: { fontSize: 9 } },
  },
}

export function buildElementCatalog() {
  const elements: ElementCatalogEntry[] = ELEMENT_TYPES.map((type) => ({
    type,
    ...ELEMENT_CATALOG_MAP[type],
  }))
  return {
    $comment:
      'Generated by npm run generate:schema from src/lib/schemas/elementCatalog.ts — do not edit by hand.',
    formatVersion: 2,
    baseProperties: {
      id: { type: 'string', description: 'UUID (auto-generated by PATCH /ops if omitted).' },
      type: { type: 'string', description: 'One of the 24 element types below (retired: label->text, table->formTable).' },
      position: { type: '{ x: number, y: number }', description: 'Section-relative position in mm (flat x/y also accepted in addElement).' },
      size: { type: '{ width: number, height: number }', description: 'Size in mm (flat width/height also accepted in addElement).' },
      zIndex: { type: 'number', description: 'Layer stacking order.', default: 1 },
      locked: { type: 'boolean', description: 'Prevent editing in designer.', default: false },
      visible: { type: 'boolean', description: 'Visibility toggle.', default: true },
      name: { type: 'string', description: 'Human-readable layer panel label.' },
      printable: { type: 'boolean', description: 'Include in PDF output.', default: true },
    },
    textStyleProperties: {
      fontSize: 'number (pt)',
      fontFamily: 'string',
      fontWeight: '"normal" | "bold"',
      fontStyle: '"normal" | "italic"',
      textDecoration: '"none" | "underline" | "line-through"',
      color: '"#RRGGBB"',
      backgroundColor: '"transparent" | "#RRGGBB"',
      textAlign: '"left" | "center" | "right" | "justify"',
      verticalAlign: '"top" | "middle" | "bottom"',
      letterSpacing: 'number (em)',
      lineHeight: 'number (multiplier)',
      paddingTop: 'number (mm)',
      paddingRight: 'number (mm)',
      paddingBottom: 'number (mm)',
      paddingLeft: 'number (mm)',
      writingMode: '"horizontal-tb" | "vertical-rl"',
      textFit: '"shrinkText" | "expandFrame"',
    },
    elementCount: elements.length,
    elements,
  }
}
