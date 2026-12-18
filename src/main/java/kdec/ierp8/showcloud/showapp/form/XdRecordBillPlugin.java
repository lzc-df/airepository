package kdec.ierp8.showcloud.showapp.form;

import java.util.ArrayList;
import java.util.EventObject;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import kd.bos.bill.AbstractBillPlugIn;
import kd.bos.dataentity.entity.DynamicObject;
import kd.bos.dataentity.entity.DynamicObjectCollection;
import kd.bos.dataentity.entity.LocaleString;
import kd.bos.dataentity.resource.ResManager;
import kd.bos.entity.datamodel.events.ChangeData;
import kd.bos.entity.datamodel.events.PropertyChangedArgs;
import kd.bos.entity.operate.result.OperationResult;
import kd.bos.form.container.Wizard;
import kd.bos.form.control.Control;
import kd.bos.form.control.StepsOption;
import kd.bos.form.control.events.StepEvent;
import kd.bos.form.control.events.WizardStepsListener;
import kd.bos.form.events.AfterDoOperationEventArgs;
import kd.bos.logging.Log;
import kd.bos.logging.LogFactory;
import kd.bos.servicehelper.BusinessDataServiceHelper;
import kd.bos.util.StringUtils;

/**
 * 消毒记录单表单插件（向导式消毒步骤处理）
 * 1. 表单加载后隐藏步骤分录，分录仅用于按步骤存储消毒照片与消毒状态；
 * 2. 向导控件（xd_record_wizard）配置在内容区顶部，按步骤分录（kdec_xd_record_step）的行顺序生成环节，
 *    环节标题为消毒步骤名称；分录行消毒状态 processing 对应环节“当前环节”，finished 对应“已结束”，
 *    unstarted 对应“未执行”；
 * 3. 点击向导环节切换选中行：内容区的图片控件（kdec_step_photo）显示该行消毒照片，仅当前环节且单据未完成时可上传，
 *    上传后写回选中行；“完成”按钮仅在选中环节为当前环节时可见；
 * 4. 点击“完成”先保存单据，再执行操作 kdec_finish_step，成功后刷新单据并重新生成向导与按钮状态。
 */
public class XdRecordBillPlugin extends AbstractBillPlugIn implements WizardStepsListener {

    private static final Log logger = LogFactory.getLog(XdRecordBillPlugin.class);

    private static final String RES_MODULE = "kdec_showapp";
    private static final String RES_PHOTO_EMPTY = "XdRecordBillPlugin_2";
    private static final String RES_NO_PROCESSING_STEP = "XdRecordBillPlugin_3";
    private static final String RES_STEP_TITLE_FALLBACK = "XdRecordBillPlugin_4";
    private static final String RES_SAVE_FAILED = "XdRecordBillPlugin_5";
    private static final String RES_FINISH_FAILED = "XdRecordBillPlugin_6";
    private static final String RES_LOG_STEP_FINISHED = "XdRecordBillPlugin_7";
    private static final String RES_LOG_STEP_BASEDATA_MISSING = "XdRecordBillPlugin_8";

    /** 步骤分录标识 */
    private static final String KEY_ENTRY_STEP = "kdec_xd_record_step";
    /** 消毒步骤基础资料实体 */
    private static final String ENTITY_STEP = "kdec_xd_step";
    /** 表头数据状态 */
    private static final String KEY_XD_STATUS = "kdec_xd_status";
    /** 分录消毒步骤基础资料字段 */
    private static final String KEY_STEP = "kdec_step";
    /** 分录消毒照片字段 */
    private static final String KEY_PHOTO = "kdec_photo";
    /** 分录消毒状态字段 */
    private static final String KEY_STEP_STATUS = "kdec_step_status";

    /** 内容区图片控件（表头字段），显示并上传当前选中环节的消毒照片 */
    private static final String KEY_STEP_PHOTO = "kdec_step_photo";
    /** 内容区中的照片面板（图片控件与“完成”按钮所在容器） */
    private static final String KEY_STEP_PANEL = "xd_step_panel";
    /** 消毒步骤分录所在的单据体面板（整体隐藏） */
    private static final String KEY_ENTRY_PANEL = "advconap";

    /** 向导控件标识（表单元数据中的 WizardAp，位于 contentpanel 顶部） */
    private static final String KEY_WIZARD = "xd_record_wizard";
    /** “完成”按钮标识（表单元数据中的 ButtonAp，位于 contentpanel 末尾） */
    private static final String KEY_BTN_FINISH = "xd_btn_finish";

    /** 页面缓存：当前选中的向导环节（步骤分录行下标） */
    private static final String CACHE_SELECTED_STEP = "_xd_record_selected_step";

    private static final String OP_SAVE = "save";
    private static final String OP_FINISH_STEP = "kdec_finish_step";
    private static final String OP_REFRESH = "refresh";

    /** 表头数据状态：进行中 */
    private static final String STATUS_PROCESSING = "processing";
    /** 表头数据状态：已完成 */
    private static final String STATUS_FINISHED = "finished";
    /** 分录消毒状态：未执行 */
    private static final String STEP_STATUS_UNSTARTED = "unstarted";

    /** 向导环节状态：未执行 */
    private static final String WIZARD_STATUS_WAIT = "wait";
    /** 向导环节状态：当前环节 */
    private static final String WIZARD_STATUS_PROCESS = "process";
    /** 向导环节状态：已结束 */
    private static final String WIZARD_STATUS_FINISH = "finish";

    private static final String WIZARD_PARAM_CURRENT_STEP = "currentStep";
    private static final String WIZARD_PARAM_CURRENT_STATUS = "currentStatus";

    private static final String BASEDATA_NAME = "name";

    /**
     * 注册事件监听：“完成”按钮与向导控件挂载监听
     */
    @Override
    public void registerListener(EventObject e) {
        super.registerListener(e);
        addClickListeners(KEY_BTN_FINISH);
        Wizard wizard = getControl(KEY_WIZARD);
        if (wizard != null) {
            wizard.addWizardStepsListener(this);
        }
    }

    /**
     * 数据绑定后：隐藏步骤分录，并按最新数据重新应用当前环节照片控件、向导与按钮
     */
    @Override
    public void afterBindData(EventObject e) {
        super.afterBindData(e);
        // 调试期间先放开步骤分录的隐藏，确认分录数据后再恢复
        // getView().setVisible(Boolean.FALSE, KEY_ENTRY_PANEL);
        applyStepPhotoState();
        refreshWizard();
    }

    /**
     * 图片控件上传或清除照片后，把图片写回当前选中的步骤分录行
     */
    @Override
    public void propertyChanged(PropertyChangedArgs e) {
        super.propertyChanged(e);
        if (!KEY_STEP_PHOTO.equals(e.getProperty().getName())) {
            return;
        }
        int selectedIndex = getSelectedIndex();
        ChangeData[] changeSet = e.getChangeSet();
        if (selectedIndex >= 0 && changeSet != null && changeSet.length > 0) {
            getModel().setValue(KEY_PHOTO, changeSet[changeSet.length - 1].getNewValue(), selectedIndex);
        }
    }

    /**
     * 操作完成后（保存、完成步骤）重新应用当前环节照片控件、向导与按钮
     */
    @Override
    public void afterDoOperation(AfterDoOperationEventArgs e) {
        super.afterDoOperation(e);
        String operateKey = e.getOperateKey();
        if (!OP_SAVE.equals(operateKey) && !OP_FINISH_STEP.equals(operateKey)) {
            return;
        }
        applyStepPhotoState();
        refreshWizard();
    }

    /**
     * 点击向导环节：切换选中的步骤分录行，并刷新照片显示、向导与按钮状态
     */
    @Override
    public void update(StepEvent e) {
        int rowIndex = e.getValue();
        int rowCount = getStepRows().size();
        if (rowIndex < 0 || rowIndex >= rowCount) {
            return;
        }
        getPageCache().put(CACHE_SELECTED_STEP, String.valueOf(rowIndex));
        applyStepPhotoState();
        refreshWizard();
    }

    /**
     * 点击“完成”：校验当前环节照片后先保存单据，再执行完成步骤操作，成功后刷新单据并重新生成向导
     */
    @Override
    public void click(EventObject e) {
        super.click(e);
        if (!(e.getSource() instanceof Control) || !KEY_BTN_FINISH.equalsIgnoreCase(((Control) e.getSource()).getKey())) {
            return;
        }
        int currentIndex = findProcessingIndex();
        if (currentIndex < 0) {
            getView().showTipNotification(ResManager.loadKDString("当前没有进行中的消毒步骤，无法完成",
                    RES_NO_PROCESSING_STEP, RES_MODULE));
            applyStepPhotoState();
            refreshWizard();
            return;
        }
        Object photo = getModel().getValue(KEY_PHOTO, currentIndex);
        if (isPhotoEmpty(photo)) {
            getView().showTipNotification(ResManager.loadKDString("请先上传消毒照片", RES_PHOTO_EMPTY, RES_MODULE));
            return;
        }

        // 第一步：保存单据，确保照片等数据落库
        OperationResult saveResult = getView().invokeOperation(OP_SAVE);
        if (saveResult == null || !saveResult.isSuccess()) {
            getView().showTipNotification(ResManager.loadKDString("单据保存失败，无法完成当前步骤",
                    RES_SAVE_FAILED, RES_MODULE));
            return;
        }

        // 第二步：执行完成步骤操作
        OperationResult finishResult = getView().invokeOperation(OP_FINISH_STEP);
        if (finishResult == null || !finishResult.isSuccess()) {
            logger.info(ResManager.loadKDString("消毒记录单[{0}]执行完成步骤操作失败", RES_FINISH_FAILED, RES_MODULE,
                    new Object[]{getModel().getDataEntity().getPkValue()}));
            return;
        }
        logger.info(ResManager.loadKDString("消毒记录单[{0}]已完成第[{1}]个消毒步骤，已刷新单据", RES_LOG_STEP_FINISHED,
                RES_MODULE, new Object[]{getModel().getDataEntity().getPkValue(), currentIndex + 1}));

        // 第三步：清除选中环节缓存并刷新单据，由 afterBindData 按最新数据重新生成向导与按钮状态
        getPageCache().remove(CACHE_SELECTED_STEP);
        getView().invokeOperation(OP_REFRESH);
    }

    /**
     * 按选中环节与步骤状态刷新图片控件：显示选中行的消毒照片，仅当前环节且单据未完成时可上传；
     * “完成”按钮仅在选择当前环节时可见
     */
    private void applyStepPhotoState() {
        int selectedIndex = getSelectedIndex();
        if (selectedIndex >= 0) {
            getModel().setValue(KEY_STEP_PHOTO, getModel().getValue(KEY_PHOTO, selectedIndex));
        }
        boolean editable = selectedIndex >= 0 && selectedIndex == findProcessingIndex() && !isBillFinished();
        getView().setEnable(Boolean.valueOf(editable), KEY_STEP_PHOTO);
        getView().setVisible(Boolean.valueOf(editable), KEY_BTN_FINISH);
    }

    /**
     * 按步骤分录行顺序重新生成向导环节，并设置选中环节
     */
    private void refreshWizard() {
        DynamicObjectCollection rows = getStepRows();
//        getView().setVisible(Boolean.valueOf(!rows.isEmpty()), KEY_WIZARD, KEY_STEP_PANEL);
        Wizard wizard = getControl(KEY_WIZARD);
        if (wizard == null) {
            logger.warn("未取到向导控件 xd_record_wizard，向导环节未刷新");
            return;
        }
        List<StepsOption> options = new ArrayList<StepsOption>(rows.size());
        for (DynamicObject row : rows) {
            options.add(new StepsOption(new LocaleString(getStepTitle(row)), null, getWizardStatus(row)));
        }
        wizard.setWizardStepsOptions(options);

        int selectedIndex = getSelectedIndex();
        Map<String, Object> currentStep = new HashMap<String, Object>(4);
        currentStep.put(WIZARD_PARAM_CURRENT_STEP, Integer.valueOf(selectedIndex));
        currentStep.put(WIZARD_PARAM_CURRENT_STATUS,
                selectedIndex >= 0 && selectedIndex < rows.size() ? getWizardStatus(rows.get(selectedIndex))
                        : WIZARD_STATUS_PROCESS);
        wizard.setWizardCurrentStep(currentStep);
        logger.info(String.format("消毒记录单向导刷新：步骤 %s 行，选中第 %s 行", rows.size(), selectedIndex));
    }

    /**
     * 获取步骤分录行集合
     */
    private DynamicObjectCollection getStepRows() {
        // 不带参数的 getDataEntity 只返回焦点分录的部分数据包，步骤分录会读成空集合
        return getModel().getDataEntity(true).getDynamicObjectCollection(KEY_ENTRY_STEP);
    }

    /**
     * 获取当前选中的环节下标：优先取页面缓存，无效时默认定位到当前环节（无当前环节则定位到最后一行）
     */
    private int getSelectedIndex() {
        int rowCount = getStepRows().size();
        if (rowCount == 0) {
            return -1;
        }
        int selectedIndex = -1;
        String cached = getPageCache().get(CACHE_SELECTED_STEP);
        if (!StringUtils.isBlank(cached)) {
            try {
                selectedIndex = Integer.parseInt(cached);
            } catch (NumberFormatException ex) {
                selectedIndex = -1;
            }
        }
        if (selectedIndex < 0 || selectedIndex >= rowCount) {
            selectedIndex = findProcessingIndex();
            if (selectedIndex < 0) {
                selectedIndex = rowCount - 1;
            }
        }
        getPageCache().put(CACHE_SELECTED_STEP, String.valueOf(selectedIndex));
        return selectedIndex;
    }

    /**
     * 查找消毒状态为进行中的步骤分录行下标，不存在时返回 -1
     */
    private int findProcessingIndex() {
        DynamicObjectCollection rows = getStepRows();
        for (int rowIndex = 0; rowIndex < rows.size(); rowIndex++) {
            if (STATUS_PROCESSING.equals(rows.get(rowIndex).getString(KEY_STEP_STATUS))) {
                return rowIndex;
            }
        }
        return -1;
    }

    /**
     * 表头数据状态是否为已完成
     */
    private boolean isBillFinished() {
        return STATUS_FINISHED.equals(getModel().getValue(KEY_XD_STATUS));
    }

    /**
     * 向导环节标题：取分录行消毒步骤基础资料的名称，缺失时使用默认文案
     */
    private String getStepTitle(DynamicObject row) {
        DynamicObject step = row.getDynamicObject(KEY_STEP);
        if (step != null) {
            if (!StringUtils.isBlank(step.getString(BASEDATA_NAME))) {
                return step.getString(BASEDATA_NAME);
            }
            // 表单数据包中的基础资料可能只有内码，按内码从缓存加载完整对象取名称
            DynamicObject loadedStep = BusinessDataServiceHelper.loadSingleFromCache(step.getPkValue(), ENTITY_STEP);
            if (loadedStep != null && !StringUtils.isBlank(loadedStep.getString(BASEDATA_NAME))) {
                return loadedStep.getString(BASEDATA_NAME);
            }
        }
        logger.info(ResManager.loadKDString("步骤分录第[{0}]行未找到消毒步骤基础资料，向导环节标题使用默认文案",
                RES_LOG_STEP_BASEDATA_MISSING, RES_MODULE, new Object[]{row.getInt("seq")}));
        return ResManager.loadKDString("步骤{0}", RES_STEP_TITLE_FALLBACK, RES_MODULE,
                new Object[]{getStepRows().indexOf(row) + 1});
    }

    /**
     * 分录行消毒状态转换为向导环节状态：processing 为当前环节，finished 为已结束，其余为未执行
     */
    private String getWizardStatus(DynamicObject row) {
        String stepStatus = row.getString(KEY_STEP_STATUS);
        if (STATUS_PROCESSING.equals(stepStatus)) {
            return WIZARD_STATUS_PROCESS;
        }
        if (STATUS_FINISHED.equals(stepStatus)) {
            return WIZARD_STATUS_FINISH;
        }
        if (STEP_STATUS_UNSTARTED.equals(stepStatus)) {
            return WIZARD_STATUS_WAIT;
        }
        // 未知状态按未执行处理
        return WIZARD_STATUS_WAIT;
    }

    /**
     * 判断消毒照片是否为空
     */
    private boolean isPhotoEmpty(Object photo) {
        if (photo == null) {
            return true;
        }
        return StringUtils.isBlank(String.valueOf(photo)) || "[]".equals(String.valueOf(photo).trim());
    }
}
