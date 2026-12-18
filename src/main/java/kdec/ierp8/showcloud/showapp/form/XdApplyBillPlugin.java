package kdec.ierp8.showcloud.showapp.form;

import java.util.Date;
import java.util.EventObject;
import java.util.HashMap;
import java.util.Map;

import kd.bos.bill.AbstractBillPlugIn;
import kd.bos.context.RequestContext;
import kd.bos.dataentity.entity.DynamicObject;
import kd.bos.dataentity.metadata.IDataEntityProperty;
import kd.bos.dataentity.metadata.dynamicobject.DynamicComplexProperty;
import kd.bos.dataentity.metadata.dynamicobject.DynamicProperty;
import kd.bos.entity.RefEntityType;
import kd.bos.entity.datamodel.events.PropertyChangedArgs;
import kd.bos.form.control.Control;
import kd.bos.form.events.AfterDoOperationEventArgs;
import kd.bos.form.field.DateEdit;
import kd.bos.logging.Log;
import kd.bos.logging.LogFactory;
import kd.bos.servicehelper.BusinessDataServiceHelper;
import kd.bos.servicehelper.user.UserServiceHelper;
import kd.bos.util.StringUtils;

/**
 * 人员申请单表单插件
 * 1. 新增时申请人默认带出当前登录用户，并带出电话号码、工号、主职部门与公司；申请人变更时重新带出；
 * 2. 申请进入时间不允许选择今天之前的日期；
 * 3. 申请状态不为“保存”时隐藏提交按钮，申请状态按取值显示不同字体颜色；
 * 4. 提交、审核操作完成后刷新界面，按最新状态更新按钮可见性与状态颜色。
 */
public class XdApplyBillPlugin extends AbstractBillPlugIn {

    private static final Log logger = LogFactory.getLog(XdApplyBillPlugin.class);

    private static final String KEY_APPLICANT = "kdec_applicant";
    private static final String KEY_PHONE = "kdec_phone";
    private static final String KEY_EMPLOYEE_NO = "kdec_employee_no";
    private static final String KEY_DEPT = "kdec_dept";
    private static final String KEY_COMPANY = "kdec_company";
    private static final String KEY_APPLY_DATE = "kdec_apply_date";
    private static final String KEY_STATUS = "kdec_xd_status";

    private static final String BTN_SUBMIT = "bar_submit";
    private static final String BTN_SUBMIT_AND_NEW = "bar_submitandnew";

    private static final String ENTITY_USER = "bos_user";
    private static final String ENTITY_ORG = "bos_org";

    private static final String OP_SUBMIT = "submit";
    private static final String OP_AUDIT = "audit";
    private static final String OP_REFRESH = "refresh";

    /** 申请状态：保存 */
    private static final String STATUS_SAVED = "saved";
    /** 申请状态：已提交 */
    private static final String STATUS_SUBMITTED = "submitted";
    /** 申请状态：已审核 */
    private static final String STATUS_AUDITED = "audited";
    /** 申请状态：消毒中 */
    private static final String STATUS_DISINFECTING = "disinfecting";
    /** 申请状态：已完成消毒 */
    private static final String STATUS_FINISHED = "finished";
    /** 申请状态：废弃 */
    private static final String STATUS_DISCARDED = "discarded";

    /** 申请状态默认字体颜色 */
    private static final String COLOR_DEFAULT = "#333333";
    /** 申请状态与字体颜色的对应关系（已提交橙色、已审核绿色、已完成消毒红色，其余状态自行配色） */
    private static final Map<String, String> STATUS_COLORS = new HashMap<String, String>(16);

    static {
        STATUS_COLORS.put(STATUS_SAVED, COLOR_DEFAULT);
        STATUS_COLORS.put(STATUS_SUBMITTED, "#FF8C00");
        STATUS_COLORS.put(STATUS_AUDITED, "#008000");
        STATUS_COLORS.put(STATUS_DISINFECTING, "#1E90FF");
        STATUS_COLORS.put(STATUS_FINISHED, "#FF0000");
        STATUS_COLORS.put(STATUS_DISCARDED, "#888888");
    }

    /** 随申请人带出的字段：电话号码、工号、部门、公司 */
    private static final String[] APPLICANT_DERIVED_FIELDS = {KEY_PHONE, KEY_EMPLOYEE_NO, KEY_DEPT, KEY_COMPANY};

    /** 组织向上查找公司的最大层级数（含部门自身） */
    private static final int ORG_LEVEL_COUNT = 4;

    /**
     * 新增时默认申请人为当前登录用户，申请状态为“保存”，并带出申请人信息
     */
    @Override
    public void afterCreateNewData(EventObject e) {
        super.afterCreateNewData(e);
        long userId = RequestContext.get().getCurrUserId();
        if (userId <= 0L) {
            logger.warn("未获取到当前登录用户，申请人未默认带出");
            return;
        }
        getModel().setValue(KEY_APPLICANT, userId);
        // 此处的赋值不会触发 propertyChanged，需直接带出申请人信息
        fillApplicantInfo();
        // 新增单据的申请状态为“保存”
        Object statusValue = getModel().getValue(KEY_STATUS);
        if (statusValue == null || StringUtils.isBlank(String.valueOf(statusValue))) {
            setValueIfStored(KEY_STATUS, STATUS_SAVED);
        }
    }

    /**
     * 数据绑定完成后，设置申请进入时间的可选下限，并按申请状态更新按钮可见性与状态颜色
     */
    @Override
    public void afterBindData(EventObject e) {
        super.afterBindData(e);
        applyApplyDateMinLimit();
        applyStatusStyle();
    }

    /**
     * 申请人变更时重新带出电话号码、工号、部门与公司
     */
    @Override
    public void propertyChanged(PropertyChangedArgs e) {
        super.propertyChanged(e);
        String key = e.getProperty().getName();
        if (KEY_APPLICANT.equals(key)) {
            fillApplicantInfo();
        }
    }

    /**
     * 提交、审核操作完成后刷新界面，按最新状态更新按钮可见性与状态颜色
     */
    @Override
    public void afterDoOperation(AfterDoOperationEventArgs e) {
        super.afterDoOperation(e);
        String operateKey = e.getOperateKey();
        if (!OP_SUBMIT.equals(operateKey) && !OP_AUDIT.equals(operateKey)) {
            return;
        }
        if (e.getOperationResult() == null || !e.getOperationResult().isSuccess()) {
            return;
        }
        // 刷新后重新绑定数据，由 afterBindData 按最新申请状态更新界面
        getView().invokeOperation(OP_REFRESH);
    }

    /**
     * 申请进入时间不允许选择今天之前的日期
     */
    private void applyApplyDateMinLimit() {
        DateEdit applyDateEdit = this.getControl(KEY_APPLY_DATE);
        if (applyDateEdit == null) {
            return;
        }
        applyDateEdit.setMinDate(new Date());
        getView().updateView(KEY_APPLY_DATE);
    }

    /**
     * 申请状态不为“保存”时隐藏提交按钮；申请状态按取值显示不同字体颜色，并锁定申请状态不允许手工修改
     */
    private void applyStatusStyle() {
        Object statusValue = getModel().getValue(KEY_STATUS);
        String status = statusValue == null ? "" : String.valueOf(statusValue);
        // 空值按“保存”处理
        boolean saved = StringUtils.isBlank(status) || STATUS_SAVED.equals(status);
        getView().setVisible(saved, BTN_SUBMIT, BTN_SUBMIT_AND_NEW);
        getView().setEnable(Boolean.FALSE, KEY_STATUS);

        Control statusControl = this.getControl(KEY_STATUS);
        if (statusControl == null) {
            return;
        }
        String color = STATUS_COLORS.get(status);
        if (color == null) {
            color = COLOR_DEFAULT;
        }
        statusControl.setCustomeStyles("color:" + color + ";");
        getView().updateView(KEY_STATUS);
    }

    /**
     * 按申请人带出电话号码、工号、部门与公司
     */
    private void fillApplicantInfo() {
        DynamicObject applicant = (DynamicObject) getModel().getValue(KEY_APPLICANT);
        Object applicantId = applicant == null ? null : applicant.getPkValue();
        if (!(applicantId instanceof Long) || ((Long) applicantId).longValue() == 0L) {
            // 申请人已清空时同步清空带出字段
            for (String fieldKey : APPLICANT_DERIVED_FIELDS) {
                setValueIfStored(fieldKey, null);
            }
            return;
        }

        DynamicObject user = BusinessDataServiceHelper.loadSingleFromCache(applicantId, ENTITY_USER);
        if (user == null) {
            logger.warn(String.format("申请人[%s]对应的用户信息未加载到，未带出申请人信息", applicantId));
            return;
        }

        // 电话号码、工号直接取自用户；电话号码仅用于界面展示，不记录日志
        setValueIfStored(KEY_PHONE, user.get("phone"));
        setValueIfStored(KEY_EMPLOYEE_NO, user.get("number"));

        // 部门取申请人主职部门（bos_user 的部门维护在任职经历分录 entryentity.dpt，表头没有部门字段），公司取该部门向上最近的法人机构
        long deptId = UserServiceHelper.getUserMainOrgId(((Long) applicantId).longValue());
        if (deptId <= 0L) {
            logger.warn(String.format("申请人[%s]未维护主职部门，部门与公司未带出", applicantId));
            return;
        }
        setValueIfStored(KEY_DEPT, loadOrg(deptId));
        Long companyId = findCompanyId(deptId);
        if (companyId != null) {
            setValueIfStored(KEY_COMPANY, loadOrg(companyId));
        }
    }

    /**
     * 从部门开始逐级向上查找最近的法人机构作为公司；未找到时取已查询到的最上级组织
     *
     * @param deptId 申请人主职部门内码
     * @return 公司内码，无法确定时返回 null
     */
    private Long findCompanyId(Long deptId) {
        Long companyId = null;
        Long topOrgId = null;
        Long orgId = deptId;
        for (int level = 0; level < ORG_LEVEL_COUNT && orgId != null && orgId.longValue() > 0L; level++) {
            // ORM 查询路径最多支持 parent.parent 两级，层级更深时无法一次查出，改为逐级向上取父组织
            DynamicObject org = BusinessDataServiceHelper.loadSingleFromCache(orgId, ENTITY_ORG);
            if (org == null) {
                logger.warn(String.format("组织[%s]信息未加载到，公司未带出", orgId));
                break;
            }
            topOrgId = orgId;
            if (org.getBoolean("fiscorporation")) {
                companyId = orgId;
                break;
            }
            DynamicObject parent = org.getDynamicObject("parent");
            Object parentId = parent == null ? null : parent.getPkValue();
            orgId = parentId instanceof Long ? (Long) parentId : null;
        }
        return companyId != null ? companyId : topOrgId;
    }

    /**
     * 按组织字段的引用实体类型加载组织对象，避免直接赋值时实体类型不一致
     *
     * @param orgId 组织内码
     * @return 组织对象，加载失败时返回 null
     */
    private DynamicObject loadOrg(Long orgId) {
        IDataEntityProperty deptProperty = findProperty(KEY_DEPT);
        if (deptProperty instanceof DynamicComplexProperty) {
            RefEntityType orgType = (RefEntityType) ((DynamicComplexProperty) deptProperty).getComplexType();
            return BusinessDataServiceHelper.loadSingleFromCache(orgId, orgType);
        }
        return BusinessDataServiceHelper.loadSingleFromCache(orgId, ENTITY_ORG);
    }

    /**
     * 仅当目标实体上该字段存在且具有存储字段名时才赋值；无存储字段名的派生显示字段由申请人字段自动显示，不得赋值
     *
     * @param fieldKey 字段标识
     * @param value 字段值
     * @return 是否已赋值
     */
    private boolean setValueIfStored(String fieldKey, Object value) {
        IDataEntityProperty property = findProperty(fieldKey);
        if (property == null) {
            logger.warn(String.format("人员申请单上不存在字段[%s]，已跳过赋值", fieldKey));
            return false;
        }
        if (!(property instanceof DynamicProperty)) {
            logger.warn(String.format("字段[%s]不是单据实体属性，已跳过赋值", fieldKey));
            return false;
        }
        DynamicProperty dynamicProperty = (DynamicProperty) property;
        if (dynamicProperty.getIsReadOnly() || StringUtils.isBlank(dynamicProperty.getAlias())) {
            logger.info(String.format("字段[%s]为无存储字段名的派生显示字段，跳过赋值，由申请人字段自动显示", fieldKey));
            return false;
        }
        getModel().setValue(fieldKey, value);
        return true;
    }

    /**
     * 在单据实体类型中查找指定标识的属性
     *
     * @param fieldKey 字段标识
     * @return 属性，不存在时返回 null
     */
    private IDataEntityProperty findProperty(String fieldKey) {
        for (IDataEntityProperty property : getModel().getDataEntityType().getProperties()) {
            if (property.getName().equals(fieldKey)) {
                return property;
            }
        }
        return null;
    }
}
