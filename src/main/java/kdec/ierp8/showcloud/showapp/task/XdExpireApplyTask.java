package kdec.ierp8.showcloud.showapp.task;

import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import kd.bos.context.RequestContext;
import kd.bos.dataentity.entity.DynamicObject;
import kd.bos.dataentity.resource.ResManager;
import kd.bos.exception.KDException;
import kd.bos.logging.Log;
import kd.bos.logging.LogFactory;
import kd.bos.message.api.EmailInfo;
import kd.bos.orm.query.QCP;
import kd.bos.orm.query.QFilter;
import kd.bos.schedule.api.StopTask;
import kd.bos.schedule.executor.AbstractTask;
import kd.bos.servicehelper.BusinessDataServiceHelper;
import kd.bos.servicehelper.TimeServiceHelper;
import kd.bos.servicehelper.message.MessageServiceHelper;
import kd.bos.servicehelper.operation.SaveServiceHelper;
import kd.bos.servicehelper.user.UserServiceHelper;
import kd.bos.servicehelper.workflow.MessageCenterServiceHelper;
import kd.bos.workflow.engine.msg.info.MessageInfo;
import kd.sdk.plugin.Plugin;

/**
 * 人员申请单超期自动关闭任务
 * <p>
 * 每天零点后由调度中心触发执行一次：
 * 1. 分页查询申请状态（kdec_xd_status）为“已审核”，且申请进入时间（kdec_apply_date）早于“当前系统日期减 1 天”的申请单，
 *    即当前时间已超过申请进入时间第二天零点的记录；每批不超过 1000 条，逐张处理，不一次性全量加载；
 * 2. 对每张申请单，先重新读取并校验状态仍为“已审核”（已为“废弃”的记录直接跳过，保证任务重复调度时不重复处理、不重复通知），
 *    将申请状态置为“废弃”并保存；保存成功后再向申请人发送消息中心通知和邮件；
 * 3. 通知发送失败时仅记录含申请单编号的日志，不回滚状态；单张申请单处理异常不影响其他申请单。
 * 申请进入时间与比较值均为日期类型，日期边界按系统时区计算。
 * 任务只读写申请状态 kdec_xd_status，不读写模板单据状态 billstatus。
 * </p>
 */
public class XdExpireApplyTask extends AbstractTask implements Plugin, StopTask {

    private static final Log logger = LogFactory.getLog(XdExpireApplyTask.class);

    /** 人员申请单表单标识 */
    private static final String ENTITY_APPLY = "kdec_xd_apply";
    /** 申请状态字段（下拉：saved/submitted/audited/disinfecting/finished/discarded） */
    private static final String KEY_STATUS = "kdec_xd_status";
    /** 申请进入时间字段（日期） */
    private static final String FIELD_APPLY_DATE = "kdec_apply_date";
    /** 申请人字段 */
    private static final String FIELD_APPLICANT = "kdec_applicant";
    /** 申请进入车间字段 */
    private static final String FIELD_APPLY_WORKSHOP = "kdec_apply_workshop";

    /** 申请状态：已审核 */
    private static final String STATUS_AUDITED = "audited";
    /** 申请状态：废弃 */
    private static final String STATUS_DISCARDED = "discarded";

    /** 查询字段：仅保留处理所需的字段 */
    private static final String SELECT_APPLY = "id,billno," + KEY_STATUS + "," + FIELD_APPLY_DATE + ","
            + FIELD_APPLICANT + "," + FIELD_APPLY_WORKSHOP;
    /** 分页查询的排序字段：按主键升序，保证分页稳定 */
    private static final String ORDER_BY_ID = "id asc";

    /** 每批处理的申请单数量上限 */
    private static final int BATCH_SIZE = 1000;

    /** 多语言资源模块 */
    private static final String RES_MODULE = "kdec_showapp";
    /** 消息标题多语言资源键 */
    private static final String RES_MESSAGE_TITLE = "XdExpireApplyTask_0";
    /** 消息内容模板多语言资源键 */
    private static final String RES_MESSAGE_CONTENT = "XdExpireApplyTask_1";

    /** 用户邮箱属性 */
    private static final String USER_PROP_EMAIL = "email";
    /** 基础资料名称属性 */
    private static final String BASEDATA_PROP_NAME = "name";
    /** 消息中心消息类型：通知 */
    private static final String MESSAGE_TYPE_NOTIFICATION = "notification";

    /** 处理结果：已关闭 */
    private static final int RESULT_CLOSED = 1;
    /** 处理结果：已跳过 */
    private static final int RESULT_SKIPPED = 2;
    /** 处理结果：处理失败 */
    private static final int RESULT_FAILED = 3;

    /**
     * 调度中心触发任务执行时的入口：分页查询过期申请单并逐张关闭、通知，最后反馈处理统计结果
     * <p>
     * 已关闭的申请单状态变为“废弃”后不再满足查询条件，因此始终查询第一页直至返回空批，
     * 避免推进页码导致跳过记录；处理失败的记录状态未变，按主键从后续批次中排除，避免重复取出；
     * 每批不超过 1000 条，逐张处理，不一次性全量加载。
     * </p>
     *
     * @param context 请求上下文
     * @param params   调度参数（本任务不使用）
     */
    @Override
    public void execute(RequestContext context, Map<String, Object> params) throws KDException {
        Date now = TimeServiceHelper.now();
        // 过期边界：当前系统日期减 1 天（即申请进入时间早于“当前日期-1天”时，当前时间已超过申请进入时间第二天零点）
        Date expireDate = addDays(startOfDay(now), -1);
        logger.info(String.format("人员申请单超期关闭任务开始，过期边界（申请进入时间早于）：%s", expireDate));
        this.feedbackProgress(0, "人员申请单超期关闭任务开始", null);

        int closedCount = 0;
        int skippedCount = 0;
        int failedCount = 0;
        int batchIndex = 0;
        // 本次执行中处理失败（状态仍为“已审核”）的申请单主键，用于从后续批次排除，避免同一条记录被反复取出
        List<Object> failedIds = new ArrayList<>();
        while (true) {
            // 响应调度中心的停止指令，已处理完的申请单不受影响
            if (this.isStop()) {
                logger.info(String.format("人员申请单超期关闭任务收到停止指令，关闭：%d，跳过：%d，失败：%d",
                        closedCount, skippedCount, failedCount));
                this.stop();
                feedbackResult(closedCount, skippedCount, failedCount);
                return;
            }
            DynamicObject[] batch = queryExpireApplyBatch(expireDate, failedIds);
            if (batch == null || batch.length == 0) {
                break;
            }
            batchIndex++;
            for (DynamicObject apply : batch) {
                int result = processOneApply(apply, now);
                if (result == RESULT_CLOSED) {
                    closedCount++;
                } else if (result == RESULT_SKIPPED) {
                    skippedCount++;
                } else {
                    failedCount++;
                    // 处理失败的记录状态未变，仍满足查询条件，记录后从后续批次中排除
                    failedIds.add(apply.getPkValue());
                }
            }
            this.feedbackProgress(0, String.format("人员申请单超期关闭任务已处理第%d批，累计关闭：%d", batchIndex, closedCount), null);
            if (batch.length < BATCH_SIZE) {
                break;
            }
        }

        logger.info(String.format("人员申请单超期关闭任务结束，关闭：%d，跳过：%d，失败：%d", closedCount, skippedCount, failedCount));
        feedbackResult(closedCount, skippedCount, failedCount);
    }

    /**
     * 调度中心主动停止任务时反馈进度后安全退出
     */
    @Override
    public void stop() throws KDException {
        super.stop();
        this.feedbackProgress(0, "人员申请单超期关闭任务收到停止指令，准备安全退出", null);
    }

    /**
     * 查询一批待处理的过期申请单：申请状态为“已审核”，且申请进入时间早于过期边界日期
     *
     * @param expireDate 过期边界日期（申请进入时间早于该日期即过期）
     * @param failedIds  本次执行中处理失败的申请单主键，从本批查询中排除
     * @return 当前批的申请单数组，无数据时返回空数组
     */
    private DynamicObject[] queryExpireApplyBatch(Date expireDate, List<Object> failedIds) {
        QFilter statusFilter = new QFilter(KEY_STATUS, QCP.equals, STATUS_AUDITED);
        QFilter dateFilter = new QFilter(FIELD_APPLY_DATE, QCP.less_than, expireDate);
        QFilter filter = statusFilter.and(dateFilter);
        if (!failedIds.isEmpty()) {
            filter = filter.and(new QFilter("id", QCP.not_in, failedIds));
        }
        return BusinessDataServiceHelper.load(ENTITY_APPLY, SELECT_APPLY, filter.toArray(), ORDER_BY_ID, 0, BATCH_SIZE);
    }

    /**
     * 处理单张申请单：先更新状态为“废弃”并保存成功后，再向申请人发送消息中心通知和邮件
     *
     * @param apply 分页查询得到的申请单
     * @param now   任务执行时的系统时间
     * @return 处理结果常量
     */
    private int processOneApply(DynamicObject apply, Date now) {
        Object pkValue = apply.getPkValue();
        String billNo = apply.getString("billno");
        DynamicObject latest;
        try {
            // 幂等保护：重新读取最新状态，状态已不是“已审核”（如已为“废弃”）时跳过，不重复处理与通知
            latest = BusinessDataServiceHelper.loadSingle(pkValue, ENTITY_APPLY, SELECT_APPLY);
            if (latest == null || !STATUS_AUDITED.equals(latest.getString(KEY_STATUS))) {
                return RESULT_SKIPPED;
            }
            // 先更新状态为“废弃”并保存成功，再发送通知
            latest.set(KEY_STATUS, STATUS_DISCARDED);
            Object[] saved = SaveServiceHelper.save(new DynamicObject[]{latest});
            if (saved == null || saved.length == 0) {
                logger.error(String.format("人员申请单[%s]状态置为废弃保存失败，未发送通知", billNo));
                return RESULT_FAILED;
            }
        } catch (Exception e) {
            logger.error(String.format("人员申请单[%s]状态置为废弃处理异常，未发送通知", billNo), e);
            return RESULT_FAILED;
        }
        // 保存成功后发送通知，通知失败仅记录含申请单编号的日志，不回滚状态
        try {
            sendNotification(latest, now);
        } catch (Exception e) {
            logger.error(String.format("人员申请单[%s]通知发送失败，申请单编号：%s", billNo, billNo), e);
        }
        return RESULT_CLOSED;
    }

    /**
     * 向申请人发送消息中心通知和邮件，内容按平台消息模板生成
     *
     * @param apply 已置为“废弃”并保存成功的申请单
     * @param now   任务执行时的系统时间
     */
    private void sendNotification(DynamicObject apply, Date now) {
        DynamicObject applicant = apply.getDynamicObject(FIELD_APPLICANT);
        if (applicant == null || !(applicant.getPkValue() instanceof Number)) {
            logger.warn(String.format("人员申请单[%s]未找到申请人，跳过通知", apply.getString("billno")));
            return;
        }
        long applicantId = ((Number) applicant.getPkValue()).longValue();
        String billNo = apply.getString("billno");
        String title = ResManager.loadKDString("人员申请单超期自动关闭通知", RES_MESSAGE_TITLE, RES_MODULE);
        String content = buildMessageContent(apply);

        // 消息中心通知：按“通知”消息类型推送，渠道由消息中心按消息类型配置决定
        MessageInfo messageInfo = new MessageInfo();
        messageInfo.setUserIds(Collections.singletonList(applicantId));
        messageInfo.setEntityNumber(ENTITY_APPLY);
        messageInfo.setTitle(title);
        messageInfo.setContent(content);
        messageInfo.setType(MESSAGE_TYPE_NOTIFICATION);
        messageInfo.setNotify(true);
        messageInfo.setSource(ENTITY_APPLY);
        messageInfo.setSendTime(now);
        Map<String, Object> sendResult = MessageCenterServiceHelper.batchSendMessages(Collections.singletonList(messageInfo));
        if (sendResult == null || !Boolean.TRUE.equals(sendResult.get("success"))) {
            logger.error(String.format("人员申请单[%s]消息中心通知发送失败，申请单编号：%s", billNo, billNo));
        }

        // 邮件：申请人维护了邮箱时单独发送邮件
        String email = queryUserEmail(applicantId);
        if (email == null || email.isEmpty()) {
            logger.info(String.format("人员申请单[%s]申请人未维护邮箱，跳过邮件通知", billNo));
            return;
        }
        EmailInfo emailInfo = new EmailInfo();
        emailInfo.setTitle(title);
        emailInfo.setContent(content);
        emailInfo.setReceiver(Collections.singletonList(email));
        MessageServiceHelper.sendEmail(emailInfo);
    }

    /**
     * 按平台消息模板生成通知内容：
     * 亲爱的棕熊工厂员工{申请人姓名}，你所提交的{申请进入时间}进入{申请进入车间名称}的申请单已超期并自动关闭，如还需进入车间，请重新发起申请！
     */
    private String buildMessageContent(DynamicObject apply) {
        DynamicObject applicant = apply.getDynamicObject(FIELD_APPLICANT);
        String applicantName = applicant == null ? "" : applicant.getString(BASEDATA_PROP_NAME);
        DynamicObject workshop = apply.getDynamicObject(FIELD_APPLY_WORKSHOP);
        String workshopName = workshop == null ? "" : workshop.getString(BASEDATA_PROP_NAME);
        Date applyDate = apply.getDate(FIELD_APPLY_DATE);
        String applyDateText = applyDate == null ? "" : TimeServiceHelper.formatDate(applyDate);
        return MessageFormat.format(ResManager.loadKDString(
                "亲爱的棕熊工厂员工{0}，你所提交的{1}进入{2}的申请单已超期并自动关闭，如还需进入车间，请重新发起申请！",
                RES_MESSAGE_CONTENT, RES_MODULE), applicantName, applyDateText, workshopName);
    }

    /**
     * 查询申请人邮箱，未维护时返回 null
     */
    private String queryUserEmail(long userId) {
        List<Map<String, Object>> users = UserServiceHelper.get(
                Collections.singletonList(userId), new String[]{USER_PROP_EMAIL}, null);
        if (users == null || users.isEmpty() || users.get(0) == null) {
            return null;
        }
        Object email = users.get(0).get(USER_PROP_EMAIL);
        return email == null ? null : email.toString();
    }

    /**
     * 取系统时间当天零点
     */
    private Date startOfDay(Date date) {
        Calendar calendar = Calendar.getInstance();
        calendar.setTime(date);
        calendar.set(Calendar.HOUR_OF_DAY, 0);
        calendar.set(Calendar.MINUTE, 0);
        calendar.set(Calendar.SECOND, 0);
        calendar.set(Calendar.MILLISECOND, 0);
        return calendar.getTime();
    }

    /**
     * 日期加减天数
     */
    private Date addDays(Date date, int amount) {
        Calendar calendar = Calendar.getInstance();
        calendar.setTime(date);
        calendar.add(Calendar.DAY_OF_MONTH, amount);
        return calendar.getTime();
    }

    /**
     * 反馈任务执行结果统计
     */
    private void feedbackResult(int closedCount, int skippedCount, int failedCount) {
        Map<String, Object> result = new HashMap<>(4);
        result.put("closedCount", closedCount);
        result.put("skippedCount", skippedCount);
        result.put("failedCount", failedCount);
        result.put("total", closedCount + skippedCount + failedCount);
        this.feedbackProgress(100, "人员申请单超期关闭任务完成", result);
    }
}