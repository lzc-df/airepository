package kdec.ierp8.showcloud.showapp.form;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EventObject;
import java.util.List;
import java.util.Map;

import kd.bos.dataentity.entity.DynamicObject;
import kd.bos.dataentity.OperateOption;
import kd.bos.dataentity.resource.ResManager;
import kd.bos.entity.datamodel.ListSelectedRow;
import kd.bos.entity.datamodel.ListSelectedRowCollection;
import kd.bos.entity.operate.result.IOperateInfo;
import kd.bos.entity.operate.result.OperationResult;
import kd.bos.form.CloseCallBack;
import kd.bos.form.FormShowParameter;
import kd.bos.form.ShowType;
import kd.bos.form.control.events.ItemClickEvent;
import kd.bos.form.events.BeforeDoOperationEventArgs;
import kd.bos.form.events.ClosedCallBackEvent;
import kd.bos.form.events.SetFilterEvent;
import kd.bos.form.operate.FormOperate;
import kd.bos.list.events.ListRowClickEvent;
import kd.bos.list.plugin.AbstractListPlugin;
import kd.bos.logging.Log;
import kd.bos.logging.LogFactory;
import kd.bos.mvc.list.ListView;
import kd.bos.orm.query.QCP;
import kd.bos.orm.query.QFilter;
import kd.bos.servicehelper.BusinessDataServiceHelper;
import kd.bos.servicehelper.operation.OperationServiceHelper;

import kdec.ierp8.showcloud.showapp.operate.XdSchemeAssignOrgOpPlugin;

/**
 * 消毒方案列表插件
 * 1. 列表查询时默认追加过滤条件：仅显示版本状态为最新版本（latest）的方案，历史版本默认不显示；该条件与用户过滤器并存；
 * 2. “分配组织”按钮仅当选中单行且该方案版本状态为 latest 时可用，其余情况置灰；
 * 3. 点击“分配组织”时，以模态对话框方式打开动态表单 kdec_xd_assign_org，通过 CustomParams 传入方案内码，
 *    并挂载对话框插件 {@link XdSchemeAssignOrgFormPlugin} 回显已分配的使用组织；
 * 4. 对话框确认后回调组织内码列表，将其转为逗号分隔字符串作为操作变量调用操作 kdec_assign_org，
 *    由服务端完成校验与回写，操作完成后刷新列表，使“使用组织”列即时显示新分配的组织。
 */
public class XdSchemeListPlugin extends AbstractListPlugin {

    private static final Log logger = LogFactory.getLog(XdSchemeListPlugin.class);

    /** 列表工具栏标识 */
    private static final String TOOLBAR_KEY = "_toolbar_";
    /** 列表控件标识 */
    private static final String BILL_LIST_KEY = "_billlist_";
    /** “分配组织”操作标识 */
    private static final String OP_ASSIGN_ORG = "kdec_assign_org";
    /** 分配组织对话框的回调标识 */
    private static final String CALLBACK_ASSIGN_ORG = "xdSchemeAssignOrg";
    /** 分配组织对话框的表单标识 */
    private static final String FORM_ASSIGN_ORG = "kdec_xd_assign_org";
    /** 对话框打开参数：方案内码 */
    private static final String PARAM_SCHEME_ID = "schemeId";

    /** 消毒方案实体 */
    private static final String ENTITY_SCHEME = "kdec_xd_scheme";
    /** 方案内码字段 */
    private static final String FIELD_ID = "id";
    /** 方案版本状态字段 */
    private static final String FIELD_VERSION_STATUS = "kdec_version_status";
    /** 版本状态：最新版本 */
    private static final String STATUS_LATEST = "latest";
    /** 组织内码分隔符 */
    private static final String ID_SEPARATOR = ",";

    private static final String RES_MODULE = "kdec_showapp";
    private static final String RES_SELECT_ONE_LATEST = "XdSchemeListPlugin_0";
    private static final String RES_ASSIGN_FAILED = "XdSchemeListPlugin_1";
    private static final String RES_ORG_IDS_INVALID = "XdSchemeListPlugin_2";

    /**
     * 注册列表工具栏的按钮点击监听
     */
    @Override
    public void registerListener(EventObject e) {
        super.registerListener(e);
        addItemClickListeners(TOOLBAR_KEY);
    }

    /**
     * 列表查询前追加默认过滤条件：仅显示版本状态为最新版本的方案，与用户过滤器并存
     */
    @Override
    public void setFilter(SetFilterEvent e) {
        // setFilter 为 IListPlugin 的默认空实现，无需调用父类
        QFilter latestFilter = new QFilter(FIELD_VERSION_STATUS, QCP.equals, STATUS_LATEST);
        e.addCustomQFilter(latestFilter);
    }

    /**
     * 行选中变化时刷新“分配组织”按钮的可用状态
     */
    @Override
    public void listRowClick(ListRowClickEvent evt) {
        // listRowClick 为 ListRowClickListener 的默认空实现，无需调用父类
        refreshAssignOrgButtonState();
    }

    /**
     * 列表数据绑定完成后，按当前选中行初始化“分配组织”按钮的可用状态
     */
    @Override
    public void afterBindData(EventObject e) {
        super.afterBindData(e);
        refreshAssignOrgButtonState();
    }

    /**
     * 工具栏按钮点击：仅处理未绑定操作的按钮；“分配组织”绑定了操作 kdec_assign_org，由 beforeDoOperation 拦截
     */
    @Override
    public void itemClick(ItemClickEvent evt) {
        super.itemClick(evt);
        if (OP_ASSIGN_ORG.equals(evt.getItemKey())) {
            openAssignOrgForm();
        }
    }

    /**
     * 操作执行前：“分配组织”是操作按钮，点击会直接执行操作而不触发 itemClick；
     * 此处取消本次直接执行，改为先打开分配组织对话框，待对话框确认后再携带组织参数调用操作
     */
    @Override
    public void beforeDoOperation(BeforeDoOperationEventArgs args) {
        super.beforeDoOperation(args);
        FormOperate formOperate = (FormOperate) args.getSource();
        if (!OP_ASSIGN_ORG.equals(formOperate.getOperateKey())) {
            return;
        }
        args.setCancel(true);
        openAssignOrgForm();
    }

    /**
     * 对话框关闭回调：确认分配后调用操作 kdec_assign_org 执行服务端校验与回写，完成后刷新列表
     */
    @Override
    public void closedCallBack(ClosedCallBackEvent e) {
        super.closedCallBack(e);
        if (!CALLBACK_ASSIGN_ORG.equals(e.getActionId())) {
            return;
        }
        Object returnData = e.getReturnData();
        logger.info(String.format("分配组织回调：返回数据类型=%s，值=%s",
                returnData == null ? "null" : returnData.getClass().getName(), returnData));
        if (!(returnData instanceof List)) {
            // 取消或未返回数据时不执行操作
            return;
        }
        Object schemeId = getPageCache().get(PARAM_SCHEME_ID);
        if (schemeId == null) {
            logger.warn("分配组织对话框已返回组织，但未找到方案内码，取消分配");
            return;
        }
        String orgIds = joinOrgIds((List<?>) returnData);
        if (orgIds == null) {
            getView().showErrorNotification(ResManager.loadKDString("所选组织内码格式不正确，无法分配组织",
                    RES_ORG_IDS_INVALID, RES_MODULE));
            return;
        }
        OperateOption option = OperateOption.create();
        option.setVariableValue(XdSchemeAssignOrgOpPlugin.OPTION_ORG_IDS, orgIds);
        OperationResult result = OperationServiceHelper.executeOperate(OP_ASSIGN_ORG, ENTITY_SCHEME,
                new Object[]{schemeId}, option);
        if (result == null || !result.isSuccess()) {
            showError(result);
            return;
        }
        refreshList();
    }

    /**
     * 校验选中行：必须选中单行且版本状态为 latest，通过后以模态对话框方式打开分配组织表单
     */
    private void openAssignOrgForm() {
        ListSelectedRowCollection selectedRows = getSelectedRows();
        if (selectedRows == null || selectedRows.size() != 1) {
            getView().showTipNotification(ResManager.loadKDString("请选择一条最新版本的方案进行分配组织",
                    RES_SELECT_ONE_LATEST, RES_MODULE));
            return;
        }
        ListSelectedRow row = selectedRows.get(0);
        Object schemeId = row.getPrimaryKeyValue();
        if (schemeId == null) {
            getView().showTipNotification(ResManager.loadKDString("请选择一条最新版本的方案进行分配组织",
                    RES_SELECT_ONE_LATEST, RES_MODULE));
            return;
        }
        if (!isLatestVersion(schemeId)) {
            getView().showTipNotification(ResManager.loadKDString("请选择一条最新版本的方案进行分配组织",
                    RES_SELECT_ONE_LATEST, RES_MODULE));
            return;
        }
        // 方案内码写入页面缓存，供对话框关闭回调时取回
        getPageCache().put(PARAM_SCHEME_ID, String.valueOf(schemeId));

        FormShowParameter showParameter = new FormShowParameter();
        showParameter.setFormId(FORM_ASSIGN_ORG);
        showParameter.getCustomParams().put(PARAM_SCHEME_ID, schemeId);
        showParameter.addCustPlugin(XdSchemeAssignOrgFormPlugin.class.getName());
        showParameter.getOpenStyle().setShowType(ShowType.Modal);
        showParameter.setCloseCallBack(new CloseCallBack(this, CALLBACK_ASSIGN_ORG));
        getView().showForm(showParameter);
    }

    /**
     * 判断方案版本状态是否为最新版本（latest）
     */
    private boolean isLatestVersion(Object schemeId) {
        DynamicObject scheme = BusinessDataServiceHelper.loadSingle(schemeId, ENTITY_SCHEME, FIELD_VERSION_STATUS);
        return scheme != null && STATUS_LATEST.equals(scheme.getString(FIELD_VERSION_STATUS));
    }

    /**
     * 按“选中单行且版本状态为 latest”刷新“分配组织”按钮的可用状态
     */
    private void refreshAssignOrgButtonState() {
        boolean enabled = false;
        ListSelectedRowCollection selectedRows = getSelectedRows();
        if (selectedRows != null && selectedRows.size() == 1) {
            Object schemeId = selectedRows.get(0).getPrimaryKeyValue();
            enabled = schemeId != null && isLatestVersion(schemeId);
        }
        getView().setEnable(enabled, new String[]{OP_ASSIGN_ORG});
    }

    /**
     * 将回调返回的组织内码列表转为逗号分隔字符串；列表为空或含无法识别的元素时返回 null。
     * 回调数据经前端往返后可能被包成嵌套列表，逐层展开处理
     */
    private String joinOrgIds(List<?> returnData) {
        List<String> ids = new ArrayList<>();
        if (collectIdStrings(returnData, ids) && !ids.isEmpty()) {
            return String.join(ID_SEPARATOR, ids);
        }
        return null;
    }

    private boolean collectIdStrings(Object item, List<String> ids) {
        if (item instanceof Collection) {
            for (Object element : (Collection<?>) item) {
                if (!collectIdStrings(element, ids)) {
                    return false;
                }
            }
            return true;
        }
        String id = toIdString(item);
        if (id == null) {
            logger.warn(String.format("分配组织回调返回无法识别的组织内码，类型=%s，值=%s",
                    item == null ? "null" : item.getClass().getName(), item));
            return false;
        }
        ids.add(id);
        return true;
    }

    /**
     * 将组织内码转换为字符串：支持数字、数字字符串、基础资料对象与含 id 的 Map，其他情况返回 null
     */
    private String toIdString(Object item) {
        if (item instanceof Number) {
            return String.valueOf(((Number) item).longValue());
        }
        if (item instanceof DynamicObject) {
            item = ((DynamicObject) item).getPkValue();
        } else if (item instanceof Map) {
            Object id = ((Map<?, ?>) item).get("id");
            if (id == null) {
                id = ((Map<?, ?>) item).get("pkValue");
            }
            item = id;
        }
        if (item instanceof Number) {
            return String.valueOf(((Number) item).longValue());
        }
        if (item instanceof CharSequence) {
            String id = item.toString().trim();
            if (!id.isEmpty()) {
                return id;
            }
        }
        return null;
    }

    /**
     * 刷新列表，使“使用组织”列即时显示新分配的组织
     */
    private void refreshList() {
        ((ListView) getView()).refresh();
    }

    /**
     * 提示操作失败信息，无具体错误信息时使用兜底提示
     */
    private void showError(OperationResult result) {
        List<String> messages = new ArrayList<>();
        if (result != null) {
            List<IOperateInfo> errorInfos = result.getAllErrorOrValidateInfo();
            if (errorInfos != null) {
                for (IOperateInfo errorInfo : errorInfos) {
                    if (errorInfo != null && errorInfo.getMessage() != null) {
                        messages.add(errorInfo.getMessage());
                    }
                }
            }
        }
        String message = messages.isEmpty()
                ? ResManager.loadKDString("分配组织失败", RES_ASSIGN_FAILED, RES_MODULE)
                : String.join("；", messages);
        getView().showErrorNotification(message);
    }
}
