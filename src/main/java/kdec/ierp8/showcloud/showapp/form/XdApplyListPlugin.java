package kdec.ierp8.showcloud.showapp.form;

import java.util.ArrayList;
import java.util.EventObject;
import java.util.List;

import kd.bos.dataentity.entity.DynamicObject;
import kd.bos.dataentity.resource.ResManager;
import kd.bos.context.RequestContext;
import kd.bos.entity.BadgeInfo;
import kd.bos.entity.datamodel.ListSelectedRow;
import kd.bos.entity.datamodel.ListSelectedRowCollection;
import kd.bos.entity.filter.FilterParameter;
import kd.bos.form.control.Toolbar;
import kd.bos.form.events.AfterDoOperationEventArgs;
import kd.bos.form.events.BeforeDoOperationEventArgs;
import kd.bos.form.events.SetFilterEvent;
import kd.bos.form.operate.FormOperate;
import kd.bos.list.BillList;
import kd.bos.list.events.ListRowClickEvent;
import kd.bos.list.plugin.AbstractListPlugin;
import kd.bos.logging.Log;
import kd.bos.logging.LogFactory;
import kd.bos.mvc.list.ListView;
import kd.bos.orm.query.QCP;
import kd.bos.orm.query.QFilter;
import kd.bos.servicehelper.QueryServiceHelper;

import kdec.ierp8.showcloud.showapp.common.XdOrgChargeHelper;

/**
 * 人员申请单列表插件
 * 1. 列表追加行权限过滤：普通员工只能看到申请人本人的申请单；车间负责人还能看到申请进入车间为其负责车间的申请单；
 * 2. “开始消毒”按钮显示徽标，徽标值为当前列表过滤条件下申请状态为已审核的申请单数量；
 * 3. 仅当选中单行且该申请单申请状态为已审核时“开始消毒”按钮可用，否则不可用；
 * 4. 点击“开始消毒”时由工具栏绑定执行操作 kdec_start_disinfect，操作前再次校验选中行，操作完成后刷新列表。
 */
public class XdApplyListPlugin extends AbstractListPlugin {

    private static final Log logger = LogFactory.getLog(XdApplyListPlugin.class);

    /** 列表工具栏标识 */
    private static final String TOOLBAR_KEY = "_toolbar_";
    /** 列表控件标识 */
    private static final String BILL_LIST_KEY = "_billlist_";
    /** “开始消毒”按钮标识 */
    private static final String BTN_START_DISINFECT = "bar_kdec_start_disinfect";
    /** “开始消毒”操作标识 */
    private static final String OP_START_DISINFECT = "kdec_start_disinfect";

    /** 人员申请单实体 */
    private static final String ENTITY_APPLY = "kdec_xd_apply";
    /** 申请单内码字段 */
    private static final String FIELD_ID = "id";
    /** 申请人字段 */
    private static final String FIELD_APPLICANT = "kdec_applicant";
    /** 申请进入车间字段 */
    private static final String FIELD_APPLY_WORKSHOP = "kdec_apply_workshop";
    /** 申请状态字段 */
    private static final String FIELD_STATUS = "kdec_xd_status";
    /** 申请状态：已审核 */
    private static final String STATUS_AUDITED = "audited";
    /** 已审核申请单数量查询字段 */
    private static final String SELECT_AUDITED_COUNT = "count(1) auditedcount";
    private static final String KEY_AUDITED_COUNT = "auditedcount";
    /** 未获取到当前登录用户时使用的无效用户内码（用于返回空列表） */
    private static final long INVALID_USER_ID = -1L;

    private static final String RES_MODULE = "kdec_showapp";
    private static final String RES_SELECT_AUDITED_APPLY = "XdApplyListPlugin_0";

    /**
     * 注册列表行选中监听，用于刷新“开始消毒”按钮的可用状态
     */
    @Override
    public void registerListener(EventObject e) {
        super.registerListener(e);
        BillList billList = getBillList();
        if (billList != null) {
            billList.addListRowClickListener(this);
        }
    }

    /**
     * 列表查询前追加行权限过滤：普通员工仅看申请人本人的申请单；车间负责人额外看到申请进入车间为其负责车间的申请单
     */
    @Override
    public void setFilter(SetFilterEvent e) {
        // setFilter 为 IListPlugin 的默认空实现，父类未声明该方法，无需调用父类
        long userId = RequestContext.get().getCurrUserId();
        if (userId <= 0L) {
            logger.warn("未获取到当前登录用户，人员申请单列表按空列表处理");
            e.addCustomQFilter(new QFilter(FIELD_ID, QCP.equals, INVALID_USER_ID));
            return;
        }
        QFilter rowFilter = new QFilter(FIELD_APPLICANT, QCP.equals, userId);
        List<Long> chargeOrgIds = XdOrgChargeHelper.getChargeOrgIds(userId);
        if (!chargeOrgIds.isEmpty()) {
            // 车间负责人：本人的申请单 或 申请进入车间为其负责车间的申请单
            rowFilter = rowFilter.or(new QFilter(FIELD_APPLY_WORKSHOP, QCP.in, chargeOrgIds));
        }
        e.addCustomQFilter(rowFilter);
    }

    /**
     * 行选中变化时刷新“开始消毒”按钮的可用状态
     */
    @Override
    public void listRowClick(ListRowClickEvent evt) {
        // listRowClick 为 ListRowClickListener 的默认空实现，父类未声明该方法，无需调用父类
        refreshStartDisinfectButtonState(evt.getListSelectedRowCollection());
    }

    /**
     * 列表数据绑定完成后，按当前过滤条件刷新“开始消毒”按钮徽标，并按选中行刷新按钮可用状态
     */
    @Override
    public void afterBindData(EventObject e) {
        super.afterBindData(e);
        refreshStartDisinfectBadge();
        refreshStartDisinfectButtonState(getSelectedRows());
    }

    /**
     * 开始消毒操作执行前再次校验：必须选中单行且申请状态为已审核，不满足时取消操作
     */
    @Override
    public void beforeDoOperation(BeforeDoOperationEventArgs e) {
        super.beforeDoOperation(e);
        if (!(e.getSource() instanceof FormOperate)) {
            return;
        }
        String operateKey = ((FormOperate) e.getSource()).getOperateKey();
        if (!OP_START_DISINFECT.equals(operateKey)) {
            return;
        }
        if (!isSingleAuditedSelected(getSelectedRows())) {
            e.setCancel(true);
            e.setCancelMessage(ResManager.loadKDString("请选择一张已审核的人员申请单后再开始消毒",
                    RES_SELECT_AUDITED_APPLY, RES_MODULE));
        }
    }

    /**
     * 开始消毒操作完成后刷新列表，使申请状态与徽标数量即时更新
     */
    @Override
    public void afterDoOperation(AfterDoOperationEventArgs e) {
        super.afterDoOperation(e);
        if (!OP_START_DISINFECT.equals(e.getOperateKey())) {
            return;
        }
        if (e.getOperationResult() == null || !e.getOperationResult().isSuccess()) {
            // 操作失败或被取消时由操作结果提示，不刷新列表
            return;
        }
        ((ListView) getView()).refresh();
    }

    /**
     * 按“选中单行且申请状态为已审核”刷新“开始消毒”按钮的可用状态
     *
     * @param selectedRows 当前选中行，为 null 时视为未选中
     */
    private void refreshStartDisinfectButtonState(ListSelectedRowCollection selectedRows) {
        getView().setEnable(isSingleAuditedSelected(selectedRows), BTN_START_DISINFECT);
    }

    /**
     * 判断是否仅选中单行且该申请单申请状态为已审核
     *
     * @param selectedRows 当前选中行
     * @return 满足条件时返回 true
     */
    private boolean isSingleAuditedSelected(ListSelectedRowCollection selectedRows) {
        if (selectedRows == null || selectedRows.size() != 1) {
            return false;
        }
        ListSelectedRow row = selectedRows.get(0);
        Object applyId = row == null ? null : row.getPrimaryKeyValue();
        if (applyId == null) {
            return false;
        }
        QFilter auditedFilter = new QFilter(FIELD_ID, QCP.equals, applyId)
                .and(new QFilter(FIELD_STATUS, QCP.equals, STATUS_AUDITED));
        return QueryServiceHelper.exists(ENTITY_APPLY, new QFilter[]{auditedFilter});
    }

    /**
     * 刷新“开始消毒”按钮徽标：徽标值为当前列表过滤条件下申请状态为已审核的申请单数量
     */
    private void refreshStartDisinfectBadge() {
        Toolbar toolbar = getToolbar();
        if (toolbar == null) {
            return;
        }
        BadgeInfo badgeInfo = new BadgeInfo();
        badgeInfo.setCount(countAuditedApplies());
        badgeInfo.setShowZero(false);
        toolbar.setBadgeInfo(BTN_START_DISINFECT, badgeInfo);
    }

    /**
     * 统计当前列表过滤条件下申请状态为已审核的申请单数量
     *
     * @return 已审核申请单数量，查询异常时返回 0
     */
    private int countAuditedApplies() {
        BillList billList = getBillList();
        if (billList == null) {
            return 0;
        }
        // 取列表实际使用的过滤条件（含过滤器与行权限过滤），再追加申请状态为已审核
        FilterParameter filterParameter = billList.generalFilterParameter();
        List<QFilter> filters = new ArrayList<>();
        if (filterParameter != null && filterParameter.getQFilters() != null) {
            filters.addAll(filterParameter.getQFilters());
        }
        filters.add(new QFilter(FIELD_STATUS, QCP.equals, STATUS_AUDITED));
        DynamicObject countRow = QueryServiceHelper.queryOne(ENTITY_APPLY, SELECT_AUDITED_COUNT,
                filters.toArray(new QFilter[0]));
        return countRow == null ? 0 : countRow.getInt(KEY_AUDITED_COUNT);
    }

    /**
     * 获取列表控件
     *
     * @return 列表控件，不存在时返回 null
     */
    private BillList getBillList() {
        return getControl(BILL_LIST_KEY);
    }

    /**
     * 获取列表工具栏控件
     *
     * @return 工具栏控件，不存在时返回 null
     */
    private Toolbar getToolbar() {
        return getControl(TOOLBAR_KEY);
    }
}
