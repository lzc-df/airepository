package kdec.ierp8.showcloud.showapp.operate;

import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import kd.bos.dataentity.entity.DynamicObject;
import kd.bos.dataentity.entity.DynamicObjectCollection;
import kd.bos.dataentity.resource.ResManager;
import kd.bos.entity.ExtendedDataEntity;
import kd.bos.entity.plugin.AbstractOperationServicePlugIn;
import kd.bos.entity.plugin.AddValidatorsEventArgs;
import kd.bos.entity.plugin.PreparePropertysEventArgs;
import kd.bos.entity.plugin.args.BeginOperationTransactionArgs;
import kd.bos.entity.plugin.args.BeforeOperationArgs;
import kd.bos.entity.validate.AbstractValidator;
import kd.bos.exception.KDBizException;
import kd.bos.logging.Log;
import kd.bos.logging.LogFactory;
import kd.bos.orm.query.QFilter;
import kd.bos.servicehelper.BusinessDataServiceHelper;
import kd.bos.servicehelper.operation.SaveServiceHelper;

/**
 * 消毒方案“分配组织”操作插件（操作编码 kdec_assign_org，操作类型 donothing）
 * 1. 校验方案版本状态（kdec_version_status）必须为 latest，历史版本不允许分配组织；
 * 2. 在操作事务内重新查询其他最新版本方案的组织分录，所选组织已被占用时抛出业务异常回滚，
 *    保证同一组织只会被一个最新版本方案使用（并发分配时后提交的事务会校验失败）；
 * 3. 校验通过后，用所选组织重建当前方案的组织分录（kdec_xd_scheme_org）并保存。
 *
 * 操作参数（OperateOption 变量，由列表/对话框插件在调用操作时设置）：
 * {@link #OPTION_ORG_IDS}：所选使用组织内码，多个以英文逗号分隔；传空字符串表示清空组织分录；未传则取消操作。
 * 操作权限由操作引擎按 kdec_assign_org 的功能权限统一校验，插件内不重复做权限判断。
 */
public class XdSchemeAssignOrgOpPlugin extends AbstractOperationServicePlugIn {

    private static final Log logger = LogFactory.getLog(XdSchemeAssignOrgOpPlugin.class);

    /** 方案编码 */
    private static final String KEY_NUMBER = "number";
    /** 方案版本状态 */
    private static final String KEY_VERSION_STATUS = "kdec_version_status";
    /** 组织分录 */
    private static final String ENTRY_ORG = "kdec_xd_scheme_org";
    /** 组织分录中的使用组织 */
    private static final String FIELD_USE_ORG = "kdec_use_org";

    /** 消毒方案实体 */
    private static final String ENTITY_SCHEME = "kdec_xd_scheme";
    /** 组织基础资料实体 */
    private static final String ENTITY_ORG = "bos_org";

    /** 版本状态：最新版本 */
    private static final String STATUS_LATEST = "latest";

    /** 操作参数：所选使用组织内码，英文逗号分隔 */
    public static final String OPTION_ORG_IDS = "kdec_xd_assign_orgids";
    /** 组织内码分隔符 */
    private static final String ID_SEPARATOR = ",";

    private static final String RES_MODULE = "kdec_showapp";
    private static final String RES_HISTORY_CANNOT_ASSIGN = "XdSchemeAssignOrgOpPlugin_0";
    private static final String RES_ORG_REFERENCED = "XdSchemeAssignOrgOpPlugin_1";
    private static final String RES_OPTION_MISSING = "XdSchemeAssignOrgOpPlugin_2";
    private static final String RES_OPTION_INVALID = "XdSchemeAssignOrgOpPlugin_3";

    /**
     * 声明操作数据包需要加载的字段：版本状态、组织分录及分录中的使用组织
     */
    @Override
    public void onPreparePropertys(PreparePropertysEventArgs e) {
        super.onPreparePropertys(e);
        List<String> fieldKeys = e.getFieldKeys();
        fieldKeys.add(KEY_NUMBER);
        fieldKeys.add(KEY_VERSION_STATUS);
        fieldKeys.add(ENTRY_ORG);
        fieldKeys.add(ENTRY_ORG + "." + FIELD_USE_ORG);
    }

    /**
     * 注册校验器：版本状态不是最新版本的方案不允许分配组织
     */
    @Override
    public void onAddValidators(AddValidatorsEventArgs e) {
        super.onAddValidators(e);
        // 匿名校验器：字段已在插件级 onPreparePropertys 中声明
        e.addValidator(new AbstractValidator() {
            @Override
            public void validate() {
                for (ExtendedDataEntity entity : getDataEntities()) {
                    DynamicObject dataEntity = entity.getDataEntity();
                    if (dataEntity == null || !STATUS_LATEST.equals(dataEntity.getString(KEY_VERSION_STATUS))) {
                        addErrorMessage(entity, ResManager.loadKDString("历史版本不可分配组织",
                                RES_HISTORY_CANNOT_ASSIGN, RES_MODULE));
                    }
                }
            }
        });
    }

    /**
     * 操作执行前（事务外）：读取操作参数中的所选组织，参数未传入时取消操作
     */
    @Override
    public void beforeExecuteOperationTransaction(BeforeOperationArgs e) {
        super.beforeExecuteOperationTransaction(e);
        DynamicObject[] dataEntities = e.getDataEntities();
        if (dataEntities == null || dataEntities.length == 0) {
            return;
        }
        String optionValue = getOption().getVariableValue(OPTION_ORG_IDS, null);
        if (optionValue == null) {
            e.setCancel(true);
            e.setCancelMessage(ResManager.loadKDString("未传入所选组织参数，无法分配组织",
                    RES_OPTION_MISSING, RES_MODULE));
        }
    }

    /**
     * 事务内处理：重新查询其他最新版本方案的组织分录占用情况，校验通过后重建当前方案的组织分录并保存
     */
    @Override
    public void beginOperationTransaction(BeginOperationTransactionArgs e) {
        super.beginOperationTransaction(e);
        DynamicObject[] dataEntities = e.getDataEntities();
        if (dataEntities == null || dataEntities.length == 0) {
            return;
        }
        List<Object> selectedOrgIds = parseSelectedOrgIds();
        List<DynamicObject> successEntities = new ArrayList<>(dataEntities.length);
        for (DynamicObject dataEntity : dataEntities) {
            assignOrgs(dataEntity, selectedOrgIds);
            successEntities.add(dataEntity);
        }
        e.setDataEntities(successEntities.toArray(new DynamicObject[0]));
    }

    /**
     * 解析操作参数中的所选组织内码（去重、保持传入顺序）；参数格式不合法时抛出业务异常
     */
    private List<Object> parseSelectedOrgIds() {
        String optionValue = getOption().getVariableValue(OPTION_ORG_IDS, "");
        Set<Object> orgIds = new LinkedHashSet<>();
        if (optionValue == null || optionValue.trim().isEmpty()) {
            return new ArrayList<>(orgIds);
        }
        String[] parts = optionValue.split(ID_SEPARATOR);
        for (String part : parts) {
            String idText = part.trim();
            if (idText.isEmpty()) {
                continue;
            }
            try {
                orgIds.add(Long.parseLong(idText));
            } catch (NumberFormatException ex) {
                throw new KDBizException(ResManager.loadKDString("所选组织参数格式不正确，无法分配组织",
                        RES_OPTION_INVALID, RES_MODULE));
            }
        }
        return new ArrayList<>(orgIds);
    }

    /**
     * 校验所选组织未被其他最新版本方案占用，然后用所选组织重建当前方案的组织分录并保存
     *
     * @param dataEntity     当前方案数据包
     * @param selectedOrgIds 所选组织内码列表，为空表示清空组织分录
     */
    private void assignOrgs(DynamicObject dataEntity, List<Object> selectedOrgIds) {
        Object schemeId = dataEntity.getPkValue();
        // 事务内重新查询：被其他最新版本方案的组织分录引用的所选组织（排除当前方案）
        List<String> referencedOrgNames = findReferencedOrgNames(schemeId, selectedOrgIds);
        if (!referencedOrgNames.isEmpty()) {
            String orgNames = String.join("、", referencedOrgNames);
            String message = MessageFormat.format(ResManager.loadKDString("{0}被其他方案引用了",
                    RES_ORG_REFERENCED, RES_MODULE), orgNames);
            logger.warn(String.format("方案[%s]分配组织失败：%s", dataEntity.getString(KEY_NUMBER), message));
            // 抛出业务异常中断操作，事务回滚，界面提示占用信息
            throw new KDBizException(message);
        }

        // 批量加载所选组织基础资料，用于重建组织分录
        DynamicObjectCollection orgRows = dataEntity.getDynamicObjectCollection(ENTRY_ORG);
        orgRows.clear();
        if (selectedOrgIds.isEmpty()) {
            SaveServiceHelper.save(new DynamicObject[]{dataEntity});
            return;
        }
        DynamicObject[] orgs = BusinessDataServiceHelper.load(ENTITY_ORG, "id,name,number",
                new QFilter[]{new QFilter("id", "in", selectedOrgIds.toArray())});
        Map<Object, DynamicObject> orgMap = new HashMap<>(orgs.length);
        for (DynamicObject org : orgs) {
            orgMap.put(org.getPkValue(), org);
        }
        for (Object orgId : selectedOrgIds) {
            DynamicObject org = orgMap.get(orgId);
            if (org == null) {
                logger.warn(String.format("组织[%s]不存在，方案[%s]的组织分录跳过该组织",
                        orgId, dataEntity.getString(KEY_NUMBER)));
                continue;
            }
            DynamicObject newRow = orgRows.addNew();
            newRow.set(FIELD_USE_ORG, org);
        }
        SaveServiceHelper.save(new DynamicObject[]{dataEntity});
    }

    /**
     * 查询所选组织中被其他最新版本方案的组织分录引用的组织名称（排除当前方案）
     *
     * @param schemeId      当前方案内码
     * @param selectedOrgIds 所选组织内码列表
     * @return 被引用的组织名称列表，按分录顺序
     */
    private List<String> findReferencedOrgNames(Object schemeId, List<Object> selectedOrgIds) {
        List<String> names = new ArrayList<>();
        if (selectedOrgIds.isEmpty()) {
            return names;
        }
        Set<Object> selectedSet = new HashSet<>(selectedOrgIds);
        QFilter[] filters = new QFilter[]{
                new QFilter(KEY_VERSION_STATUS, "=", STATUS_LATEST),
                new QFilter("id", "!=", schemeId),
                new QFilter(ENTRY_ORG + "." + FIELD_USE_ORG, "in", selectedOrgIds.toArray())};
        DynamicObject[] otherSchemes = BusinessDataServiceHelper.load(ENTITY_SCHEME,
                ENTRY_ORG + "." + FIELD_USE_ORG, filters);
        for (DynamicObject otherScheme : otherSchemes) {
            DynamicObjectCollection otherRows = otherScheme.getDynamicObjectCollection(ENTRY_ORG);
            for (DynamicObject row : otherRows) {
                DynamicObject org = row.getDynamicObject(FIELD_USE_ORG);
                if (org == null || !selectedSet.contains(org.getPkValue())) {
                    continue;
                }
                String orgName = org.getString("name");
                if (!names.contains(orgName)) {
                    names.add(orgName);
                }
            }
        }
        return names;
    }
}
