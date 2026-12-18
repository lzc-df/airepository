package kdec.ierp8.showcloud.showapp.report;

import kd.bos.dataentity.entity.DynamicObject;
import kd.bos.dataentity.entity.DynamicObjectCollection;
import kd.bos.dataentity.metadata.IDataEntityProperty;
import kd.bos.dataentity.resource.ResManager;
import kd.bos.entity.report.FilterInfo;
import kd.bos.entity.report.FilterItemInfo;
import kd.bos.entity.report.ReportColumn;
import kd.bos.entity.report.ReportQueryParam;
import kd.bos.filter.FilterColumn;
import kd.bos.form.control.events.FilterContainerInitEvent;
import kd.bos.report.ReportList;
import kd.bos.report.events.CellStyleRule;
import kd.bos.report.plugin.AbstractReportFormPlugin;
import kd.bos.servicehelper.TimeServiceHelper;

import java.math.BigDecimal;
import java.util.Calendar;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 消毒统计报表表单插件。
 * <p>
 * 1. 报表打开时将年份过滤条件默认值设为当前年份（用户可修改）；
 * 2. 查询前若年份条件缺失则补当前年份；
 * 3. 申请进入车间行的总数量小于等于 10 时整行背景标红；
 * 4. 绑定数据后在报表底部追加合计行（各月份列与总数量列分别求和）。
 * </p>
 * 列标识约定（需与报表数据插件 XdDisinfectStatReportListPlugin 输出列一致）：
 * 申请进入车间列 {@link #COL_WORKSHOP}，月份列 {@link #COL_MONTH_PREFIX} + 月份序号（1 至 12），
 * 总数量列 {@link #COL_TOTAL_QTY}；年份过滤条件标识 {@link #FILTER_YEAR}。
 */
public class XdDisinfectStatReportPlugin extends AbstractReportFormPlugin {

    private static final String RES_MODULE = "kdec_showapp";
    private static final String RES_TOTAL_LABEL = "XdDisinfectStatReportPlugin_0";

    /** 报表列表控件标识 */
    private static final String GRID_KEY = "reportlistap";
    /** 年份过滤条件标识 */
    private static final String FILTER_YEAR = "kdec_year";
    /** 申请进入车间列标识 */
    private static final String COL_WORKSHOP = "kdec_apply_workshop";
    /** 月份列标识前缀，完整标识为前缀加月份序号 */
    private static final String COL_MONTH_PREFIX = "kdec_month_";
    /** 总数量列标识 */
    private static final String COL_TOTAL_QTY = "kdec_total_qty";
    /** 整行标红的总数量上限（小于等于该值标红） */
    private static final BigDecimal RED_ROW_MAX_QTY = BigDecimal.TEN;
    /** 标红背景色 */
    private static final String ROW_RED_COLOR = "#FF0000";

    /**
     * 报表打开时设置年份过滤条件默认值。
     * 仅在过滤字段尚无默认值时设置为当前年份，不覆盖用户已修改的值。
     */
    @Override
    public void filterContainerInit(FilterContainerInitEvent contInitEvent, ReportQueryParam queryParam) {
        super.filterContainerInit(contInitEvent, queryParam);
        FilterColumn yearColumn = contInitEvent.getFilterColumn(FILTER_YEAR);
        if (yearColumn == null) {
            return;
        }
        List<Object> defaultValues = yearColumn.getDefaultValues();
        boolean hasDefaultValue = false;
        if (defaultValues != null) {
            for (Object defaultValue : defaultValues) {
                if (defaultValue != null) {
                    hasDefaultValue = true;
                    break;
                }
            }
        }
        if (!hasDefaultValue) {
            yearColumn.setDefaultValue(String.valueOf(getCurrentYear()));
        }
    }

    /**
     * 查询前检查年份过滤条件，缺失时补当前年份，保证数据插件能取到年份参数。
     */
    @Override
    public void beforeQuery(ReportQueryParam queryParam) {
        super.beforeQuery(queryParam);
        FilterInfo filter = queryParam.getFilter();
        if (filter == null) {
            filter = new FilterInfo();
            queryParam.setFilter(filter);
        }
        FilterItemInfo yearItem = filter.getFilterItem(FILTER_YEAR);
        if (yearItem == null) {
            filter.addFilterItem(FILTER_YEAR, String.valueOf(getCurrentYear()));
        }
    }

    /**
     * 设置单元格样式规则：总数量小于等于 10 的行，各列背景色均标红，实现整行标红。
     */
    @Override
    public void setCellStyleRules(List<CellStyleRule> cellStyleRules) {
        super.setCellStyleRules(cellStyleRules);
        if (cellStyleRules == null) {
            return;
        }
        ReportList reportList = this.getControl(GRID_KEY);
        if (reportList == null) {
            return;
        }
        List<ReportColumn> columns = reportList.getReportColumnList(reportList.getColumns());
        if (columns == null) {
            return;
        }
        String condition = COL_TOTAL_QTY + " <= " + RED_ROW_MAX_QTY.toPlainString();
        for (ReportColumn column : columns) {
            if (column == null || column.getFieldKey() == null) {
                continue;
            }
            CellStyleRule rule = new CellStyleRule();
            rule.setFieldKey(column.getFieldKey());
            rule.setCondition(condition);
            rule.setBackgroundColor(ROW_RED_COLOR);
            cellStyleRules.add(rule);
        }
    }

    /**
     * 绑定数据后在报表底部追加合计行：合计行为前面各行各月份列与总数量列的合计。
     * 先移除此前追加的合计行再重新计算，避免重复追加。
     */
    @Override
    public void processRowData(String gridPK, DynamicObjectCollection rowData, ReportQueryParam queryParam) {
        super.processRowData(gridPK, rowData, queryParam);
        if (!GRID_KEY.equals(gridPK) || rowData == null || rowData.isEmpty()) {
            return;
        }
        String totalLabel = ResManager.loadKDString("合计", RES_TOTAL_LABEL, RES_MODULE);
        for (int i = rowData.size() - 1; i >= 0; i--) {
            DynamicObject row = rowData.get(i);
            if (hasProperty(row, COL_WORKSHOP) && totalLabel.equals(row.getString(COL_WORKSHOP))) {
                rowData.remove(i);
            }
        }
        if (rowData.isEmpty()) {
            return;
        }
        Map<String, BigDecimal> sums = new LinkedHashMap<>();
        for (DynamicObject row : rowData) {
            for (IDataEntityProperty prop : row.getDataEntityType().getProperties()) {
                String key = prop.getName();
                if (!isSumColumn(key)) {
                    continue;
                }
                BigDecimal value = toDecimal(row.get(key));
                if (value == null) {
                    continue;
                }
                BigDecimal sum = sums.get(key);
                sums.put(key, sum == null ? value : sum.add(value));
            }
        }
        if (sums.isEmpty()) {
            return;
        }
        DynamicObject totalRow = rowData.addNew();
        if (hasProperty(totalRow, COL_WORKSHOP)) {
            totalRow.set(COL_WORKSHOP, totalLabel);
        }
        for (Map.Entry<String, BigDecimal> entry : sums.entrySet()) {
            totalRow.set(entry.getKey(), entry.getValue());
        }
    }

    /**
     * 获取当前年份（取平台服务器时间）。
     */
    private int getCurrentYear() {
        Date now = TimeServiceHelper.now();
        Calendar calendar = Calendar.getInstance();
        calendar.setTime(now);
        return calendar.get(Calendar.YEAR);
    }

    /**
     * 判断列是否参与合计：月份列与总数量列。
     */
    private boolean isSumColumn(String key) {
        return COL_TOTAL_QTY.equals(key) || (key != null && key.startsWith(COL_MONTH_PREFIX));
    }

    /**
     * 判断数据包是否包含指定标识的属性。
     */
    private boolean hasProperty(DynamicObject row, String key) {
        for (IDataEntityProperty prop : row.getDataEntityType().getProperties()) {
            if (key.equals(prop.getName())) {
                return true;
            }
        }
        return false;
    }

    /**
     * 将数值类型的列值转换为 BigDecimal，非数值或空值返回 null。
     */
    private BigDecimal toDecimal(Object value) {
        if (value instanceof BigDecimal) {
            return (BigDecimal) value;
        }
        if (value instanceof Number) {
            return new BigDecimal(value.toString());
        }
        return null;
    }
}
