package kdec.ierp8.showcloud.showapp.form;

import java.util.EventObject;
import java.util.Map;

import kd.bos.base.AbstractBasePlugIn;
import kd.bos.bill.BillShowParameter;
import kd.bos.bill.OperationStatus;
import kd.bos.dataentity.entity.DynamicObject;
import kd.bos.dataentity.entity.DynamicObjectCollection;
import kd.bos.dataentity.resource.ResManager;
import kd.bos.entity.datamodel.events.AfterAddRowEventArgs;
import kd.bos.entity.datamodel.events.PropertyChangedArgs;
import kd.bos.entity.operate.result.OperationResult;
import kd.bos.form.ClientActions;
import kd.bos.form.IClientViewProxy;
import kd.bos.form.builder.ListRowStyleBuilder;
import kd.bos.form.events.AfterDoOperationEventArgs;
import kd.bos.form.events.BeforeDoOperationEventArgs;
import kd.bos.form.events.ClientCallBackEvent;
import kd.bos.form.field.BasedataEdit;
import kd.bos.form.field.events.BeforeF7PrepareUserOrgsEvent;
import kd.bos.form.field.events.BeforeF7SelectEvent;
import kd.bos.form.field.events.BeforeF7SelectListener;
import kd.bos.form.operate.FormOperate;
import kd.bos.list.ListShowParameter;
import kd.bos.logging.Log;
import kd.bos.logging.LogFactory;
import kd.bos.orm.query.QFilter;
import kd.bos.servicehelper.BusinessDataServiceHelper;
import kd.bos.servicehelper.QueryServiceHelper;

/**
 * 消毒方案表单插件
 * 1. 新增时按消毒等级编码顺序默认生成三行等级分录，并设置行颜色，等级分录不允许增删行；
 * 2. 步骤子单据体嵌套在等级分录下，选择消毒步骤时按子行所属父行的消毒等级过滤可选步骤；
 * 3. 非新增状态锁定方案编码与名称；
 * 4. 版本状态为 history 时锁定步骤子单据体并隐藏“发布”按钮；
 * 5. 点击“发布”先保存，保存成功后再执行发布操作，发布完成后刷新或切换到新版本方案。
 */
public class XdSchemeFormPlugin extends AbstractBasePlugIn implements BeforeF7SelectListener {

    private static final Log logger = LogFactory.getLog(XdSchemeFormPlugin.class);

    private static final String KEY_NUMBER = "number";
    private static final String KEY_NAME = "name";
    private static final String KEY_VERSION_STATUS = "kdec_version_status";

    private static final String ENTRY_LEVEL = "kdec_xd_scheme_level";
    private static final String FIELD_LEVEL = "kdec_level";
    private static final String ENTRY_STEP = "kdec_xd_scheme_step";
    private static final String FIELD_STEP = "kdec_step";
    private static final String FIELD_STEP_REMARK = "kdec_step_remark";

    private static final String BTN_PUBLISH = "kdec_publish_scheme";
    private static final String BTN_LEVEL_ADD = "tb_new";
    private static final String BTN_LEVEL_DEL = "tb_del";

    private static final String ENTITY_SCHEME = "kdec_xd_scheme";
    private static final String ENTITY_LEVEL = "kdec_xd_level";

    private static final String STATUS_LATEST = "latest";
    private static final String STATUS_HISTORY = "history";

    private static final String OP_SAVE = "save";
    private static final String OP_REFRESH = "refresh";
    private static final String OP_LEVEL_NEW_ENTRY = "newentry_kdec_xd_scheme_level";
    private static final String OP_LEVEL_DELETE_ENTRY = "deleteentry_kdec_xd_scheme_level";
    private static final String OP_STEP_NEW_ENTRY = "newentry_kdec_xd_scheme_step";
    private static final String OP_STEP_DELETE_ENTRY = "deleteentry_kdec_xd_scheme_step";

    private static final String RES_MODULE = "kdec_showapp";
    private static final String RES_SELECT_LEVEL_FIRST = "XdSchemeFormPlugin_0";
    private static final String RES_SAVE_FAILED = "XdSchemeFormPlugin_1";
    private static final String RES_LEVEL_ENTRY_LOCKED = "XdSchemeFormPlugin_2";
    private static final String RES_HISTORY_NOT_PUBLISH = "XdSchemeFormPlugin_3";

    /** 新增方案时默认生成的等级分录行数 */
    private static final int DEFAULT_LEVEL_ROW_COUNT = 3;
    /** 新建后用于补发等级分录行颜色的客户端回调名称 */
    private static final String CB_APPLY_LEVEL_STYLE = "xd_apply_level_style";
    /** 等级分录三行依次使用的行背景色 */
    private static final String[] LEVEL_ROW_COLORS = {"#FFF4E5", "#E8F4FF", "#EAF7EA"};
    /** 步骤子单据体中需要随版本状态锁定的字段 */
    private static final String[] STEP_LOCK_FIELDS = {FIELD_STEP, FIELD_STEP_REMARK};

    /** 标记正在由插件触发发布操作，避免 beforeDoOperation 重复拦截 */
    private boolean publishing = false;

    /**
     * 注册消毒步骤 F7 监听
     */
    @Override
    public void registerListener(EventObject e) {
        super.registerListener(e);
        BasedataEdit stepEdit = this.getControl(FIELD_STEP);
        if (stepEdit != null) {
            stepEdit.addBeforeF7SelectListener(this);
        }
    }

    /**
     * 新增方案时，按消毒等级编码顺序默认生成三行等级分录并带出消毒等级
     */
    @Override
    public void afterCreateNewData(EventObject e) {
        super.afterCreateNewData(e);
        // 先一次性查出编码顺序靠前的消毒等级内码，再批量加载后赋值，避免循环访问数据库
        QFilter[] filters = new QFilter[]{new QFilter("enable", "=", "1"), new QFilter("status", "=", "C")};
        DynamicObjectCollection levels = QueryServiceHelper.query(ENTITY_LEVEL, "id", filters, "number asc",
                DEFAULT_LEVEL_ROW_COUNT);
        if (levels == null || levels.isEmpty()) {
            return;
        }
        int count = Math.min(levels.size(), DEFAULT_LEVEL_ROW_COUNT);
        Object[] levelIds = new Object[count];
        for (int i = 0; i < count; i++) {
            levelIds[i] = levels.get(i).get("id");
        }
        Map<Object, DynamicObject> levelMap = BusinessDataServiceHelper.loadFromCache(levelIds, ENTITY_LEVEL);

        int[] rowIndexes = getModel().batchCreateNewEntryRow(ENTRY_LEVEL, count);
        for (int i = 0; i < count; i++) {
            DynamicObject level = levelMap.get(levelIds[i]);
            if (level == null) {
                logger.warn(String.format("消毒等级[%s]未加载到，等级分录第%d行未带出消毒等级", levelIds[i], i + 1));
                continue;
            }
            getModel().setValue(FIELD_LEVEL, level, rowIndexes[i]);
        }
        // 新建单据不会在 afterCreateNewData 之后触发 afterBindData；此时前端尚未渲染分录行，
        // 直接下发的行样式会被随后的整表数据刷新覆盖，因此登记客户端回调，待前端渲染完成后再补发
        applyLevelRowStyle();
        getView().addClientCallBack(CB_APPLY_LEVEL_STYLE);
    }

    /**
     * 客户端回调：前端完成本轮渲染后，重新应用等级分录行颜色
     */
    @Override
    public void clientCallBack(ClientCallBackEvent e) {
        if (CB_APPLY_LEVEL_STYLE.equals(e.getName())) {
            applyLevelRowStyle();
        }
    }

    /**
     * 数据绑定完成后，重新计算表头字段锁定、发布按钮可见性、等级分录行颜色与步骤子单据体锁定
     */
    @Override
    public void afterBindData(EventObject e) {
        super.afterBindData(e);
        applyHeaderControl();
        applyLevelRowStyle();
        applyStepEntryLock();
    }

    /**
     * 步骤子单据体新增行后，按版本状态重新应用行级锁定
     */
    @Override
    public void afterAddRow(AfterAddRowEventArgs e) {
        super.afterAddRow(e);
        if (ENTRY_LEVEL.equals(e.getEntryProp().getName())) {
            applyLevelRowStyle();
            return;
        }
        applyStepEntryLock();
    }

    /**
     * 版本状态变化时重新计算控件状态
     */
    @Override
    public void propertyChanged(PropertyChangedArgs e) {
        super.propertyChanged(e);
        if (KEY_VERSION_STATUS.equals(e.getProperty().getName())) {
            applyHeaderControl();
            applyStepEntryLock();
        }
    }

    /**
     * 选择消毒步骤前，按子行所属父行的消毒等级过滤可选消毒步骤；父行未选择消毒等级时取消选择
     */
    @Override
    public void beforeF7Select(BeforeF7SelectEvent e) {
        if (!FIELD_STEP.equals(e.getProperty().getName())) {
            return;
        }
        DynamicObject level = findParentLevel(e.getRow());
        if (logger.isInfoEnabled()) {
            logger.info(String.format("消毒步骤F7：子行下标=%d，等级分录当前行=%d，父行消毒等级=%s", e.getRow(),
                    getModel().getEntryCurrentRowIndex(ENTRY_LEVEL), level == null ? "null" : level.getPkValue()));
        }
        if (level == null) {
            e.setCancel(true);
            getView().showTipNotification(ResManager.loadKDString("请先选择消毒等级", RES_SELECT_LEVEL_FIRST, RES_MODULE));
            return;
        }
        // 消毒步骤基础资料的消毒等级字段必须等于父行的消毒等级
        QFilter stepFilter = new QFilter("kdec_level", "=", level.getPkValue());
        if (e.getFormShowParameter() instanceof ListShowParameter) {
            ((ListShowParameter) e.getFormShowParameter()).getListFilterParameter().setFilter(stepFilter);
        } else {
            e.addCustomQFilter(stepFilter);
        }
    }

    /**
     * F7 组织准备事件：本插件无需处理
     */
    @Override
    public void beforeF7PrepareUserOrgs(BeforeF7PrepareUserOrgsEvent e) {
        // 无需按组织处理 F7 数据，保持默认行为
    }

    /**
     * 操作执行前：禁止等级分录增删行；历史版本禁止步骤增删行；点击“发布”时先保存，保存成功后再执行发布操作
     */
    @Override
    public void beforeDoOperation(BeforeDoOperationEventArgs args) {
        super.beforeDoOperation(args);
        FormOperate formOperate = (FormOperate) args.getSource();
        String operateKey = formOperate.getOperateKey();
        if (OP_LEVEL_NEW_ENTRY.equals(operateKey) || OP_LEVEL_DELETE_ENTRY.equals(operateKey)) {
            // 等级分录由系统默认生成，不允许增删行
            args.setCancel(true);
            args.setCancelMessage(ResManager.loadKDString("等级分录由系统按消毒等级默认生成，不允许增删行", RES_LEVEL_ENTRY_LOCKED, RES_MODULE));
            return;
        }
        if ((OP_STEP_NEW_ENTRY.equals(operateKey) || OP_STEP_DELETE_ENTRY.equals(operateKey)) && isHistoryVersion()) {
            args.setCancel(true);
            args.setCancelMessage(ResManager.loadKDString("历史版本不允许增删步骤", RES_HISTORY_NOT_PUBLISH, RES_MODULE));
            return;
        }
        if (!BTN_PUBLISH.equals(operateKey) || publishing) {
            return;
        }
        // 拦截本次直接发布，改为先保存再发布，确保发布操作插件读取到最新数据
        args.setCancel(true);
        if (isHistoryVersion()) {
            getView().showTipNotification(ResManager.loadKDString("历史版本不允许发布", RES_HISTORY_NOT_PUBLISH, RES_MODULE));
            return;
        }
        OperationResult saveResult = getView().invokeOperation(OP_SAVE);
        if (saveResult == null || !saveResult.isSuccess()) {
            getView().showTipNotification(ResManager.loadKDString("保存失败，已取消发布，请先处理保存校验提示", RES_SAVE_FAILED, RES_MODULE));
            return;
        }
        publishing = true;
        try {
            getView().invokeOperation(BTN_PUBLISH);
        } finally {
            publishing = false;
        }
    }

    /**
     * 发布操作完成后刷新界面；发布产生新版本方案时，界面切换为加载新版本方案
     */
    @Override
    public void afterDoOperation(AfterDoOperationEventArgs e) {
        super.afterDoOperation(e);
        if (!BTN_PUBLISH.equals(e.getOperateKey())) {
            return;
        }
        OperationResult result = e.getOperationResult();
        if (result == null || !result.isSuccess()) {
            return;
        }
        DynamicObject dataEntity = getModel().getDataEntity();
        Object currentId = dataEntity.getPkValue();
        String number = dataEntity.getString(KEY_NUMBER);
        // 发布产生新版本时，新方案与原方案编码相同、版本状态为 latest，且内码不同于当前方案
        QFilter[] filters = new QFilter[]{
                new QFilter(KEY_NUMBER, "=", number),
                new QFilter(KEY_VERSION_STATUS, "=", STATUS_LATEST),
                new QFilter("id", "!=", currentId)};
        DynamicObject newVersion = QueryServiceHelper.queryOne(ENTITY_SCHEME, "id", filters);
        if (newVersion == null || newVersion.get("id") == null) {
            // 未产生新版本，直接刷新当前界面
            getView().invokeOperation(OP_REFRESH);
            return;
        }
        BillShowParameter showParameter = new BillShowParameter();
        showParameter.setFormId(ENTITY_SCHEME);
        showParameter.setPkId(newVersion.get("id"));
        showParameter.setStatus(OperationStatus.EDIT);
        // 沿用当前界面的打开方式（弹窗或新页签）
        showParameter.getOpenStyle().setShowType(getView().getFormShowParameter().getOpenStyle().getShowType());
        getView().showForm(showParameter);
        getView().close();
    }

    /**
     * 当前方案版本状态是否为历史版本
     */
    private boolean isHistoryVersion() {
        return STATUS_HISTORY.equals(getModel().getValue(KEY_VERSION_STATUS));
    }

    /**
     * 定位子行所属的等级分录父行：子单据体在界面上按勾选的父行展示，父行即等级分录当前行，
     * 通过表单模型按行取值拿消毒等级；父行未选择消毒等级时返回 null
     */
    private DynamicObject findParentLevel(int stepRowIndex) {
        if (stepRowIndex < 0) {
            return null;
        }
        int currentLevelRow = getModel().getEntryCurrentRowIndex(ENTRY_LEVEL);
        if (currentLevelRow < 0 || currentLevelRow >= getModel().getEntryRowCount(ENTRY_LEVEL)) {
            return null;
        }
        Object level = getModel().getValue(FIELD_LEVEL, currentLevelRow);
        return level instanceof DynamicObject ? (DynamicObject) level : null;
    }

    /**
     * 表头控制：非新增状态锁定编码与名称；历史版本隐藏发布按钮；等级分录禁止增删行
     */
    private void applyHeaderControl() {
        boolean isNew = OperationStatus.ADDNEW.equals(getView().getFormShowParameter().getStatus());
        boolean isHistory = isHistoryVersion();
        // 修改已有方案时锁定方案编码与名称
        getView().setEnable(Boolean.valueOf(isNew), new String[]{KEY_NUMBER, KEY_NAME});
        // 仅最新版本显示“发布”按钮
        getView().setVisible(Boolean.valueOf(!isHistory), new String[]{BTN_PUBLISH});
        // 等级分录不允许增删行
        getView().setEnable(Boolean.FALSE, new String[]{BTN_LEVEL_ADD, BTN_LEVEL_DEL});
    }

    /**
     * 等级分录按行设置不同的行背景色（分录行级重载，需在 afterBindData 中重新应用）
     */
    private void applyLevelRowStyle() {
        int rowCount = getModel().getEntryRowCount(ENTRY_LEVEL);
        if (rowCount == 0) {
            return;
        }
        IClientViewProxy proxy = getView().getService(IClientViewProxy.class);
        ListRowStyleBuilder rowStyleBuilder = ClientActions.createRowStyleBuilder();
        for (int i = 0; i < rowCount; i++) {
            // buildStyle 只把样式收进 builder，必须 build 后才会进入待下发列表
            rowStyleBuilder.setBackColor(LEVEL_ROW_COLORS[i % LEVEL_ROW_COLORS.length])
                    .setRows(new int[]{i})
                    .buildStyle();
        }
        rowStyleBuilder.build().invokeControlMethod(proxy, ENTRY_LEVEL);
    }

    /**
     * 历史版本时逐行锁定步骤子单据体的消毒步骤与说明字段（子单据体行下标为跨父行的全局下标，表头级 setEnable 重载对分录字段无效）
     */
    private void applyStepEntryLock() {
        boolean isHistory = isHistoryVersion();
        int rowCount = getModel().getEntryRowCount(ENTRY_STEP);
        for (int rowIndex = 0; rowIndex < rowCount; rowIndex++) {
            getView().setEnable(Boolean.valueOf(!isHistory), rowIndex, STEP_LOCK_FIELDS);
        }
    }
}
