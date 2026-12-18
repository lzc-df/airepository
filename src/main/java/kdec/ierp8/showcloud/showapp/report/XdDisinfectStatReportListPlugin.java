package kdec.ierp8.showcloud.showapp.report;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

import kd.bos.algo.Algo;
import kd.bos.algo.DataSet;
import kd.bos.algo.DataType;
import kd.bos.algo.Field;
import kd.bos.algo.Row;
import kd.bos.algo.RowMeta;
import kd.bos.dataentity.entity.LocaleString;
import kd.bos.dataentity.resource.ResManager;
import kd.bos.db.DB;
import kd.bos.db.DBRoute;
import kd.bos.entity.report.AbstractReportColumn;
import kd.bos.entity.report.AbstractReportListDataPlugin;
import kd.bos.entity.report.DecimalReportColumn;
import kd.bos.entity.report.DynamicReportColumnEvent;
import kd.bos.entity.report.FilterInfo;
import kd.bos.entity.report.ReportColumn;
import kd.bos.entity.report.ReportQueryParam;
import kd.bos.logging.Log;
import kd.bos.logging.LogFactory;
import kd.bos.servicehelper.TimeServiceHelper;

/**
 * 消毒统计报表数据插件
 * 1. 获取动态列时，按查询年份内有数据的月份生成月份列（1 至 12 月，只生成有数据的月份），并在最后追加“总数量”列；行维度为申请进入车间；
 * 2. 查询时按申请进入车间与申请进入时间所在月份分组，统计数据状态为“已完成”的消毒记录单数量；
 * 3. 年份取自报表过滤条件，默认为当前年份；年份不是 1900 至 2100 之间的四位整数时提示“年份不合法”并返回空数据集。
 */
public class XdDisinfectStatReportListPlugin extends AbstractReportListDataPlugin {

    private static final Log logger = LogFactory.getLog(XdDisinfectStatReportListPlugin.class);

    private static final String RES_MODULE = "kdec_showapp";
    private static final String RES_YEAR_INVALID = "XdDisinfectStatReportListPlugin_0";
    private static final String RES_MONTH_CAPTION = "XdDisinfectStatReportListPlugin_1";
    private static final String RES_TOTAL_CAPTION = "XdDisinfectStatReportListPlugin_2";
    private static final String RES_WORKSHOP_CAPTION = "XdDisinfectStatReportListPlugin_3";

    /** 报表过滤条件中的年份过滤项标识 */
    private static final String FILTER_YEAR = "kdec_year";
    /** 合法年份下限 */
    private static final int MIN_YEAR = 1900;
    /** 合法年份上限 */
    private static final int MAX_YEAR = 2100;
    /** 四位整数年份格式 */
    private static final Pattern YEAR_PATTERN = Pattern.compile("\\d{4}");
    /** 年份不合法时使用的标记值 */
    private static final int INVALID_YEAR = -1;

    /** 消毒记录单表头字段：申请进入车间 */
    private static final String FIELD_APPLY_WORKSHOP = "kdec_apply_workshop";
    /** 消毒记录单表头字段：申请进入时间 */
    private static final String FIELD_APPLY_DATE = "kdec_apply_date";
    /** 消毒记录单表头字段：数据状态 */
    private static final String FIELD_RECORD_STATUS = "kdec_xd_status";
    /** 数据状态：已完成 */
    private static final String STATUS_FINISHED = "finished";

    /** 消毒记录单物理表（实体 kdec_xd_record 的表别名） */
    private static final String TABLE_RECORD = "tk_kdec_xd_record";
    /** 申请进入车间内码列（字段 kdec_apply_workshop 的列别名） */
    private static final String COLUMN_WORKSHOP_ID = "fk_kdec_apply_workshop";
    /** 申请进入时间列（字段 kdec_apply_date 的列别名） */
    private static final String COLUMN_APPLY_DATE = "fk_kdec_apply_date";
    /** 数据状态列（字段 kdec_xd_status 的列别名） */
    private static final String COLUMN_RECORD_STATUS = "fk_kdec_xd_status";
    /** 消毒记录单所在数据库路由 */
    private static final String DB_ROUTE_KEY = "secd";

    /** 结果数据集中申请进入车间字段 */
    private static final String KEY_WORKSHOP = "kdec_apply_workshop";
    /** 结果数据集中月份列字段前缀（与表单插件 XdDisinfectStatReportPlugin 的合计列约定一致） */
    private static final String KEY_MONTH_PREFIX = "kdec_month_";
    /** 结果数据集中总数量列字段（与表单插件 XdDisinfectStatReportPlugin 的合计列约定一致） */
    private static final String KEY_TOTAL = "kdec_total_qty";
    /** 申请进入车间引用的基础资料实体 */
    private static final String ENTITY_ORG = "bos_org";
    /** 基础资料显示属性 */
    private static final String ORG_DISPLAY_PROP = "name";

    /** 一年的月份数 */
    private static final int MONTHS_OF_YEAR = 12;
    /** 查询进度：开始统计 */
    private static final int PROGRESS_QUERY = 20;
    /** 查询进度：组装结果 */
    private static final int PROGRESS_BUILD = 70;
    /** 数量精度 */
    private static final int COUNT_SCALE = 0;

    /** 按车间与月份分组统计已完成消毒记录单数量的 KSQL（参数化，值通过 ? 绑定） */
    private static final String SQL_MONTH_COUNT = "select " + COLUMN_WORKSHOP_ID + " as workshopid"
            + ", month(" + COLUMN_APPLY_DATE + ") as monthno"
            + ", count(*) as billcount"
            + " from " + TABLE_RECORD
            + " where " + COLUMN_RECORD_STATUS + " = ?"
            + " and " + COLUMN_APPLY_DATE + " >= ?"
            + " and " + COLUMN_APPLY_DATE + " < ?"
            + " group by " + COLUMN_WORKSHOP_ID + ", month(" + COLUMN_APPLY_DATE + ")"
            + " order by " + COLUMN_WORKSHOP_ID;

    /**
     * 触发时机：获取动态列时。
     * 按查询年份内有数据的月份生成月份列，并在最后追加“总数量”列。
     */
    @Override
    public void getDynamicColumns(DynamicReportColumnEvent event) {
        super.getDynamicColumns(event);
        if (event == null) {
            return;
        }
        event.setColumns(buildColumns(this.getQueryParam()));
    }

    /**
     * 触发时机：报表初始化列定义后。
     * 报表设计器中未定义的动态列（车间、月份列、总数量列）在此补充，已存在的列按字段标识去重。
     */
    @Override
    public List<AbstractReportColumn> getColumns(List<AbstractReportColumn> columns) {
        List<AbstractReportColumn> result = columns == null ? new ArrayList<>() : columns;
        Set<String> existKeys = new LinkedHashSet<>();
        for (AbstractReportColumn column : result) {
            if (column instanceof ReportColumn) {
                existKeys.add(((ReportColumn) column).getFieldKey());
            }
        }
        for (ReportColumn column : buildColumns(this.getQueryParam())) {
            if (!existKeys.contains(column.getFieldKey())) {
                result.add(column);
            }
        }
        return result;
    }

    /**
     * 触发时机：报表查询时。
     * 按申请进入车间与申请进入时间所在月份分组统计数据状态为“已完成”的消毒记录单数量，返回车间行的月份数量与总数量。
     */
    @Override
    public DataSet query(ReportQueryParam queryParam, Object selectedObj) {
        int year = resolveYear(queryParam);
        if (year == INVALID_YEAR) {
            String message = ResManager.loadKDString("年份不合法", RES_YEAR_INVALID, RES_MODULE, new Object[0]);
            if (queryParam != null) {
                queryParam.setMessage(message);
            }
            logger.warn(message);
            return buildDataSet(new TreeMap<Long, Map<Integer, BigDecimal>>(), new ArrayList<Integer>());
        }
        this.setProgress(PROGRESS_QUERY);
        // 数据库分组聚合结果：月份 -> 车间内码 -> 已完成消毒记录单数量
        TreeMap<Integer, Map<Long, BigDecimal>> monthWorkshopCounts = queryMonthWorkshopCounts(year);
        List<Integer> months = new ArrayList<>(monthWorkshopCounts.keySet());
        this.setProgress(PROGRESS_BUILD);
        // 转换为：车间内码 -> 月份 -> 数量
        TreeMap<Long, Map<Integer, BigDecimal>> workshopMonthCounts = new TreeMap<>();
        for (Map.Entry<Integer, Map<Long, BigDecimal>> monthEntry : monthWorkshopCounts.entrySet()) {
            for (Map.Entry<Long, BigDecimal> workshopEntry : monthEntry.getValue().entrySet()) {
                workshopMonthCounts.computeIfAbsent(workshopEntry.getKey(), key -> new TreeMap<>())
                        .put(monthEntry.getKey(), workshopEntry.getValue());
            }
        }
        return buildDataSet(workshopMonthCounts, months);
    }

    /**
     * 解析查询年份：取报表过滤条件中的年份，未填写时默认为当前年份；不是 1900 至 2100 之间的四位整数时返回 INVALID_YEAR。
     */
    private int resolveYear(ReportQueryParam queryParam) {
        int currentYear = currentYear();
        if (queryParam == null) {
            return currentYear;
        }
        FilterInfo filter = queryParam.getFilter();
        if (filter == null) {
            return currentYear;
        }
        Object value = filter.getValue(FILTER_YEAR);
        if (value == null) {
            return currentYear;
        }
        String yearText = String.valueOf(value).trim();
        if (yearText.isEmpty()) {
            return currentYear;
        }
        if (!YEAR_PATTERN.matcher(yearText).matches()) {
            return INVALID_YEAR;
        }
        int year = Integer.parseInt(yearText);
        if (year < MIN_YEAR || year > MAX_YEAR) {
            return INVALID_YEAR;
        }
        return year;
    }

    /**
     * 当前年份（按平台系统时间）
     */
    private int currentYear() {
        Calendar calendar = Calendar.getInstance();
        calendar.setTime(TimeServiceHelper.now());
        return calendar.get(Calendar.YEAR);
    }

    /**
     * 数据库分组聚合查询：按申请进入车间与申请进入时间所在月份分组，统计数据状态为已完成的消毒记录单数量。
     * 返回：月份 -> 车间内码 -> 数量，仅遍历聚合结果，不在内存中遍历消毒记录单明细。
     */
    private TreeMap<Integer, Map<Long, BigDecimal>> queryMonthWorkshopCounts(int year) {
        TreeMap<Integer, Map<Long, BigDecimal>> monthWorkshopCounts = new TreeMap<>();
        Calendar calendar = Calendar.getInstance();
        calendar.set(year, Calendar.JANUARY, 1, 0, 0, 0);
        calendar.set(Calendar.MILLISECOND, 0);
        Date yearBegin = calendar.getTime();
        calendar.set(year + 1, Calendar.JANUARY, 1, 0, 0, 0);
        calendar.set(Calendar.MILLISECOND, 0);
        Date yearEnd = calendar.getTime();
        Object[] params = new Object[]{STATUS_FINISHED, new Timestamp(yearBegin.getTime()), new Timestamp(yearEnd.getTime())};
        try (DataSet dataSet = DB.queryDataSet(getClass().getName() + "#queryMonthWorkshopCounts",
                DBRoute.of(DB_ROUTE_KEY), SQL_MONTH_COUNT, params)) {
            while (dataSet.hasNext()) {
                Row row = dataSet.next();
                Long workshopId = toLong(row.get(0));
                Integer month = toInteger(row.get(1));
                BigDecimal count = toDecimal(row.get(2));
                if (workshopId == null || month == null || month < 1 || month > MONTHS_OF_YEAR || count == null) {
                    continue;
                }
                monthWorkshopCounts.computeIfAbsent(month, key -> new TreeMap<>()).put(workshopId, count);
            }
        }
        return monthWorkshopCounts;
    }

    /**
     * 构建报表列：申请进入车间列、有数据的月份列（按月份升序）、总数量列。
     */
    private List<ReportColumn> buildColumns(ReportQueryParam queryParam) {
        List<ReportColumn> columns = new ArrayList<>();
        ReportColumn workshopColumn = new ReportColumn();
        workshopColumn.setFieldKey(KEY_WORKSHOP);
        workshopColumn.setCaption(new LocaleString(ResManager.loadKDString("申请进入车间",
                RES_WORKSHOP_CAPTION, RES_MODULE, new Object[0])));
        workshopColumn.setFieldType(ReportColumn.TYPE_BASEDATA);
        workshopColumn.setEntityId(ENTITY_ORG);
        workshopColumn.setDisplayProp(ORG_DISPLAY_PROP);
        columns.add(workshopColumn);

        int year = resolveYear(queryParam);
        if (year != INVALID_YEAR) {
            for (Integer month : queryMonthWorkshopCounts(year).keySet()) {
                columns.add(createCountColumn(KEY_MONTH_PREFIX + month,
                        ResManager.loadKDString("{0}月", RES_MONTH_CAPTION, RES_MODULE, new Object[]{month})));
            }
        }
        columns.add(createCountColumn(KEY_TOTAL,
                ResManager.loadKDString("总数量", RES_TOTAL_CAPTION, RES_MODULE, new Object[0])));
        return columns;
    }

    /**
     * 创建数量类型的报表列
     */
    private DecimalReportColumn createCountColumn(String fieldKey, String caption) {
        DecimalReportColumn column = new DecimalReportColumn();
        column.setFieldKey(fieldKey);
        column.setCaption(new LocaleString(caption));
        column.setScale(COUNT_SCALE);
        return column;
    }

    /**
     * 按车间行组装结果数据集：申请进入车间、各月份列、总数量列
     */
    private DataSet buildDataSet(TreeMap<Long, Map<Integer, BigDecimal>> workshopMonthCounts, List<Integer> months) {
        List<Field> fields = new ArrayList<>();
        fields.add(new Field(KEY_WORKSHOP, DataType.LongType));
        for (Integer month : months) {
            fields.add(new Field(KEY_MONTH_PREFIX + month, DataType.BigDecimalType));
        }
        fields.add(new Field(KEY_TOTAL, DataType.BigDecimalType));
        RowMeta rowMeta = new RowMeta(fields.toArray(new Field[0]));

        List<Object[]> rows = new ArrayList<>(workshopMonthCounts.size());
        for (Map.Entry<Long, Map<Integer, BigDecimal>> workshopEntry : workshopMonthCounts.entrySet()) {
            Map<Integer, BigDecimal> monthCounts = workshopEntry.getValue();
            Object[] row = new Object[fields.size()];
            int index = 0;
            row[index++] = workshopEntry.getKey();
            BigDecimal total = BigDecimal.ZERO;
            for (Integer month : months) {
                BigDecimal count = monthCounts.get(month);
                if (count == null) {
                    count = BigDecimal.ZERO;
                }
                row[index++] = count;
                total = total.add(count);
            }
            row[index] = total;
            rows.add(row);
        }
        return Algo.create(getClass().getName() + "#buildDataSet").createDataSet(rows, rowMeta);
    }

    /**
     * 数值类型安全转换：聚合结果在不同数据库下的返回类型可能不同
     */
    private Long toLong(Object value) {
        return value instanceof Number ? Long.valueOf(((Number) value).longValue()) : null;
    }

    /**
     * 数值类型安全转换：聚合结果在不同数据库下的返回类型可能不同
     */
    private Integer toInteger(Object value) {
        return value instanceof Number ? Integer.valueOf(((Number) value).intValue()) : null;
    }

    /**
     * 数值类型安全转换：聚合结果在不同数据库下的返回类型可能不同
     */
    private BigDecimal toDecimal(Object value) {
        if (value instanceof BigDecimal) {
            return (BigDecimal) value;
        }
        return value instanceof Number ? new BigDecimal(((Number) value).toString()) : null;
    }
}
