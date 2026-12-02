/**************************************************************************
 *  Copyright (C) 2026 by Richard Crook                                   *
 *  https://github.com/dazzle50/JPlannerFX                                *
 *                                                                        *
 *  This program is free software: you can redistribute it and/or modify  *
 *  it under the terms of the GNU General Public License as published by  *
 *  the Free Software Foundation, either version 3 of the License, or     *
 *  (at your option) any later version.                                   *
 *                                                                        *
 *  This program is distributed in the hope that it will be useful,       *
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of        *
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the         *
 *  GNU General Public License for more details.                          *
 *                                                                        *
 *  You should have received a copy of the GNU General Public License     *
 *  along with this program.  If not, see http://www.gnu.org/licenses/    *
 **************************************************************************/

package rjc.jplanner.plan.schedule;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.function.Function;

import rjc.jplanner.plan.Plan;
import rjc.jplanner.plan.TimeSpan;
import rjc.jplanner.plan.TimeSpan.Unit;
import rjc.jplanner.plan.calendars.Calendar;
import rjc.jplanner.plan.calendars.WorkingCalendar;
import rjc.jplanner.plan.days.DayType;
import rjc.jplanner.plan.days.DayType.Direction;
import rjc.jplanner.plan.tasks.Dependency;
import rjc.jplanner.plan.tasks.Dependency.DependencyType;
import rjc.jplanner.plan.tasks.Task;
import rjc.jplanner.plan.tasks.TaskCalculatedValues;
import rjc.jplanner.plan.tasks.TaskTiming;
import rjc.jplanner.plan.tasks.TaskType;
import rjc.jplanner.plan.tasks.TaskWarning;
import rjc.jplanner.plan.tasks.Tasks;
import rjc.table.data.types.Date;
import rjc.table.data.types.DateTime;
import rjc.table.data.types.Time;

/*************************************************************************************************/
/******************** Prepares supported tasks and calculates bounded task dates *****************/
/*************************************************************************************************/

final class TaskDateCalculation
{
  private static final int                       MAX_DATE_TASKS    = 1_000;             // task limit
  private static final long                      MAX_CALENDAR_WORK = 1_000_000;         // visit limit

  private static final Comparator<TaskState>     STATE_ORDER       = Comparator
      .comparingInt( ( TaskState state ) -> state.m_priority ).reversed()
      .thenComparingInt( state -> state.m_taskNumber );                                 // graph order

  private final DateTime                         m_planStart;                           // plan default start captured for this invocation
  private final WorkingCalendar                  m_calendar;                            // validated project calendar
  private final IdentityHashMap<Task, TaskState> m_statesByTask;                        // task identity lookup for graph and dates
  private final List<TaskState>                  m_orderedTasks;                        // dependency-ready priority order
  private final int                              m_maxPeriods;                          // largest referenced day-type period count
  private final long                             m_calendarSearches;                    // bounded searches required by supported inputs
  private final long                             m_baseWork;                            // row, dependency and calendar configuration visits
  private final boolean                          m_countCalendarWork;                   // per-date accounting for automatic runs
  private long                                   m_remainingDates  = MAX_CALENDAR_WORK; // shared calendar-date visits remaining
  private String                                 m_calendarLimitReason;                 // set only when a visit is refused
  private AdmittedCalculation<?>                 m_admission;                           // current validated calculation, if any
  private boolean                                m_calculationStarted;                  // staged task state has been used

  // staged results and the first expected failure from the same pass
  record StagedResults<T>( Map<Task, T> results, IllegalArgumentException firstFailure )
  {
  }

  // admission fixes the horizon and the type of results the pass will produce
  final class AdmittedCalculation<T>
  {
    private final DateTime               m_limit;     // validated calculation horizon
    private final Function<TaskState, T> m_stageTask; // produces the requested result for each task

    /*************************************** constructor *****************************************/
    private AdmittedCalculation( DateTime limit, Function<TaskState, T> stageTask )
    {
      m_limit = limit;
      m_stageTask = stageTask;
    }

    /***************************************** calculate *****************************************/
    StagedResults<T> calculate()
    {
      if ( m_admission != this )
        throw new IllegalStateException( "Date calculation is no longer admitted" );

      // consume admission before traversal so a failed pass cannot be retried with used task state
      m_admission = null;
      m_calculationStarted = true;

      // preserve task identity and retain independent results after expected failures
      var results = new IdentityHashMap<Task, T>( m_orderedTasks.size() );
      TaskFailure firstFailure = null;
      for ( TaskState state : m_orderedTasks )
      {
        calculateTaskTiming( state, m_limit );
        results.put( state.m_task, m_stageTask.apply( state ) );
        if ( firstFailure == null )
          firstFailure = state.m_failure;
      }
      return new StagedResults<>( Collections.unmodifiableMap( results ), firstFailure );
    }
  }

  // dependency links, captured inputs and staged timing for one task in this invocation
  private static class TaskState
  {
    private final Task           m_task;           // original task identity
    private final int            m_taskNumber;     // task number captured for this run
    private final int            m_priority;       // priority captured for this run
    private Dependency[]         m_predecessors;   // captured predecessor links in input order
    private int                  m_incoming;       // predecessors still awaiting graph processing
    private ArrayList<TaskState> m_successors;     // tasks released by graph processing
    private TimeSpan             m_duration;       // validated duration copied for calculation
    private TimeSpan             m_rounding;       // validated optional end rounding
    private DateTime             m_enteredStart;   // fixed start, or null for ASAP
    private DateTime             m_deadline;       // warning deadline captured for quantity staging
    private boolean              m_startValidated; // start satisfies this task's supported dependency bounds
    private long                 m_durationMillis; // working-millisecond target, or -1 for another duration basis
    private TaskTiming           m_timing;         // staged dates, never applied by date calculation
    private TaskFailure          m_failure;        // expected calculation failure or unavailable required bound

    /*************************************** constructor *****************************************/
    private TaskState( Task task, int index )
    {
      // capture task identity, list position and priority for one dependency-ordering pass
      m_task = task;
      m_taskNumber = index;
      m_priority = task.getPriority();
    }
  }

  // expected bounded calculation failures remain distinct from unexpected implementation errors.
  private static class TaskFailure extends IllegalArgumentException
  {
    private static final long serialVersionUID = 1L; // exception serialization version

    /*************************************** constructor *****************************************/
    private TaskFailure( String message )
    {
      super( message );
    }

    /*************************************** constructor *****************************************/
    private TaskFailure( String message, RuntimeException cause )
    {
      super( message, cause );
    }
  }

  /***************************************** constructor *****************************************/
  // one calculation per instance; callers must serialize model edits throughout preparation and calculation.
  TaskDateCalculation( Plan plan )
  {
    // prepare an attempt that will use the caller's explicit horizon
    this( plan, false );
  }

  /***************************************** constructor *****************************************/
  TaskDateCalculation( Plan plan, boolean countCalendarWork )
  {
    // prepare private working data without changing inputs or retained calculated results
    m_countCalendarWork = countCalendarWork;

    Objects.requireNonNull( plan, "plan" );

    // validate plan structure before allocating task states
    m_planStart = plan.getDefaultStart();
    if ( m_planStart == null )
      throw new IllegalArgumentException( "Plan default start is required" );
    Tasks tasks = plan.getTasks();
    if ( tasks.size() > MAX_CALENDAR_WORK )
      throw new IllegalArgumentException( "Too many plan rows for scheduling preflight" );
    tasks.buildHierarchy();
    int taskCount = tasks.getNotNullCount();
    if ( taskCount > MAX_DATE_TASKS )
      throw new IllegalArgumentException( "Scheduling preflight supports at most " + MAX_DATE_TASKS + " tasks" );

    // validate calendar ownership and build the dependency order once
    m_maxPeriods = validateProjectCalendar( plan );
    Calendar calendar = plan.getDefaultCalendar();
    // charge each date lookup to this run, including repeated visits when measuring the project span
    m_calendar = countCalendarWork ? date -> visitCalendarDate( calendar, date ) : calendar;

    m_statesByTask = new IdentityHashMap<>( taskCount );
    m_orderedTasks = orderTasks( tasks, taskCount, m_statesByTask );

    // capture supported inputs and count bounded calendar searches
    long searches = 0;
    long edges = 0;
    for ( TaskState state : m_orderedTasks )
    {
      try
      {
        searches += prepareTask( state );
      }
      catch ( IllegalArgumentException failure )
      {
        throw new IllegalArgumentException( "Task " + state.m_taskNumber + ": " + failure.getMessage(), failure );
      }
      edges += state.m_predecessors == null ? 0 : state.m_predecessors.length;
    }

    // admit graph and calendar configuration work before any date searches
    m_calendarSearches = searches;
    m_baseWork = (long) tasks.size() + edges + plan.getDayTypes().size() + calendar.getNormals().size()
        + calendar.getExceptions().size();
    if ( m_baseWork > MAX_CALENDAR_WORK )
      throw new IllegalArgumentException(
          "Scheduling preflight workload exceeds " + MAX_CALENDAR_WORK + " estimated visits" );
  }

  /*************************************** visitCalendarDate *************************************/
  private DayType visitCalendarDate( Calendar calendar, Date date )
  {
    // stop further calendar work when the shared budget is spent
    if ( m_remainingDates == 0 )
    {
      if ( m_calendarLimitReason == null )
        m_calendarLimitReason = String.format( Locale.ROOT, "Calculation limit reached after %,d calendar date visits",
            MAX_CALENDAR_WORK );
      throw new TaskFailure( m_calendarLimitReason );
    }
    m_remainingDates--;
    return calendar.getDayType( date );
  }

  /************************************ getCalendarLimitReason ***********************************/
  String getCalendarLimitReason()
  {
    // report whether a calendar visit was refused during the attempt
    return m_calendarLimitReason;
  }

  /**************************************** getTaskCount *****************************************/
  int getTaskCount()
  {
    return m_orderedTasks.size();
  }

  /***************************************** admitDates ******************************************/
  AdmittedCalculation<TaskTiming> admitDates( DateTime limit )
  {
    // admit staging of task dates only
    return admit( limit, false, 0, state -> state.m_timing );
  }

  /**************************************** admitResults *****************************************/
  AdmittedCalculation<Schedule.TaskResult> admitResults( DateTime limit )
  {
    // admit staging of dates, quantities and warnings for ordinary tasks
    return admit( limit, true, 0, this::calculateTaskResult );
  }

  /************************************ admitResultsWithProject **********************************/
  AdmittedCalculation<Schedule.TaskResult> admitResultsWithProject( DateTime limit )
  {
    // admit calculation of ordinary task results and the project duration measurement

    // the project duration can span the whole admitted interval even for instantaneous tasks
    return admit( limit, true, m_orderedTasks.isEmpty() ? 0 : 1, this::calculateTaskResult );
  }

  /******************************************* admit *********************************************/
  private <T> AdmittedCalculation<T> admit( DateTime limit, boolean quantities, int extraCalendarSearches,
      Function<TaskState, T> stageTask )
  {
    // admit a single-use calculation after checking its horizon and applicable workload limit
    if ( m_calculationStarted )
      throw new IllegalStateException( "Date calculation has already started" );

    // keep horizon admission separate from input preflight; neither phase searches calendar dates
    m_admission = null;
    Objects.requireNonNull( limit, "limit" );
    if ( !m_countCalendarWork )
      checkEstimatedWork( limit, quantities, extraCalendarSearches );

    // retain the checked horizon and measurement scope for the later pass
    var admission = new AdmittedCalculation<>( limit, stageTask );
    m_admission = admission;
    return admission;
  }

  /************************************** checkEstimatedWork *************************************/
  private void checkEstimatedWork( DateTime limit, boolean quantities, int extraCalendarSearches )
  {
    // check whether the supplied horizon can be searched within the estimated workload limit
    long limitMillis = limit.toSerialMilliseconds();
    long earliestMillis = limitMillis;
    long searches = m_calendarSearches + extraCalendarSearches;
    for ( TaskState state : m_orderedTasks )
    {
      DateTime start = state.m_enteredStart == null ? m_planStart : state.m_enteredStart;
      long startMillis = start.toSerialMilliseconds();
      if ( startMillis > limitMillis )
        throw new IllegalArgumentException(
            "Task " + state.m_taskNumber + ": Start " + start + " is after calculation limit " + limit );
      earliestMillis = Math.min( earliestMillis, startMillis );

      // budget duration measurement even when a task might fail or finish at its start
      Unit unit = state.m_duration.getUnit();
      if ( quantities && ( unit == Unit.SECONDS || unit == Unit.MINUTES || unit == Unit.HOURS || unit == Unit.DAYS ) )
        searches++;
    }

    // include a spare date for stored 24:00 starts and both period scans on a completion date.
    long days = Math.floorDiv( limitMillis, Time.MILLIS_PER_DAY ) - Math.floorDiv( earliestMillis, Time.MILLIS_PER_DAY )
        + 2;
    long periodWork = 2L * m_maxPeriods + 1;
    // divide the remaining budget before multiplying, including extremely distant calculation limits.
    if ( searches > 0 && days > ( MAX_CALENDAR_WORK - m_baseWork ) / searches / periodWork )
      throw new IllegalArgumentException( "Date calculation workload exceeds " + MAX_CALENDAR_WORK
          + " estimated visits; choose an earlier limit or fewer tasks" );
  }

  /*********************************** validateProjectCalendar ***********************************/
  private static int validateProjectCalendar( Plan plan )
  {
    // validate project-calendar ownership and structure, returning the largest work-period count
    Calendar calendar = plan.getDefaultCalendar();
    var calendars = plan.getCalendars();
    boolean ownedCalendar = false;
    // value equality cannot make a distinct calendar belong to this plan
    for ( int index = 0; calendar != null && index < calendars.size(); index++ )
      if ( calendars.get( index ) == calendar )
      {
        ownedCalendar = true;
        break;
      }
    if ( !ownedCalendar )
      throw new IllegalArgumentException( "Project default calendar is missing or does not belong to this plan" );
    if ( calendar.getAnchor() == null || calendar.getNormals().isEmpty() || calendar.getNormals().size() > 99 )
      throw new IllegalArgumentException( "Project default calendar has an invalid anchor or cycle" );
    if ( (long) plan.getDayTypes().size() + calendar.getNormals().size()
        + calendar.getExceptions().size() > MAX_CALENDAR_WORK )
      throw new IllegalArgumentException(
          "Project calendar configuration exceeds the date calculation workload limit" );

    var ownedDays = new IdentityHashMap<DayType, Boolean>();
    for ( DayType day : plan.getDayTypes() )
      if ( day != null )
        ownedDays.put( day, Boolean.TRUE );
    int maxPeriods = 0;
    for ( DayType day : calendar.getNormals() )
    {
      if ( day == null || !ownedDays.containsKey( day ) )
        throw new IllegalArgumentException( "Project calendar cycle has a missing or foreign day type" );
      maxPeriods = Math.max( maxPeriods, day.getWorkPeriods().size() );
    }
    for ( var exception : calendar.getExceptions().entrySet() )
    {
      DayType day = exception.getValue();
      if ( exception.getKey() == null || day == null || !ownedDays.containsKey( day ) )
        throw new IllegalArgumentException( "Project calendar exception has a missing date or foreign day type" );
      maxPeriods = Math.max( maxPeriods, day.getWorkPeriods().size() );
    }
    return maxPeriods;
  }

  /***************************************** prepareTask *****************************************/
  private static int prepareTask( TaskState state )
  {
    // validate supported task inputs, capture calculation values and count bounded calendar searches
    Task task = state.m_task;
    if ( task.getIndent() != 0 )
      throw new IllegalArgumentException( "Outline tasks are not supported in date calculation" );
    if ( task.getTaskType() != TaskType.ASAP_FIXED_DURATION && task.getTaskType() != TaskType.START_ON_DURATION )
      throw new IllegalArgumentException(
          "Only ASAP-duration and Start-on-duration tasks are supported in date calculation" );
    if ( task.getValue( Task.FIELD.Resources.ordinal() ) != null )
      throw new IllegalArgumentException( "Resource assignments are not supported in date calculation" );
    if ( task.getPriority() < 0 || task.getPriority() > 999 )
      throw new IllegalArgumentException( "Priority must be between 0 and 999" );

    state.m_duration = TimeSpan.parse( task.getValue( Task.FIELD.Duration.ordinal() ) );
    if ( state.m_duration == null )
      throw new IllegalArgumentException( "Duration is required" );
    if ( state.m_duration.getNumber() == 0 )
      state.m_durationMillis = 0;
    else
      state.m_durationMillis = switch ( state.m_duration.getUnit() )
      {
        case SECONDS, MINUTES, HOURS -> IntervalProgress.toTargetMillis( state.m_duration );
        case DAYS, WEEKS, MONTHS, YEARS -> -1;
      };

    state.m_rounding = TimeSpan.parse( task.getValue( Task.FIELD.Rounding.ordinal() ) );
    state.m_deadline = (DateTime) task.getValue( Task.FIELD.Deadline.ordinal() );
    if ( state.m_rounding != null && state.m_rounding.getNumber() <= 0 )
      throw new IllegalArgumentException( "End rounding must be positive or absent" );
    if ( task.getTaskType() == TaskType.START_ON_DURATION )
    {
      state.m_enteredStart = (DateTime) task.getValue( Task.FIELD.Start.ordinal() );
      if ( state.m_enteredStart == null )
        throw new IllegalArgumentException( "Start-on date is required" );
    }

    int searches = state.m_durationMillis > 0
        || state.m_duration.getUnit() == Unit.DAYS && state.m_duration.getNumber() > 0 ? 1 : 0;
    return searches + prepareDependencies( state.m_predecessors );
  }

  /************************************* prepareDependencies *************************************/
  private static int prepareDependencies( Dependency[] predecessors )
  {
    // validate supported dependencies and count their bounded calendar searches
    if ( predecessors == null )
      return 0;

    int searches = 0;
    for ( Dependency dependency : predecessors )
    {
      if ( ( dependency.type != DependencyType.FS && dependency.type != DependencyType.SS )
          || dependency.lag100ths < 0 )
        throw new IllegalArgumentException(
            "Only nonnegative FS and SS dependencies are supported in date calculation" );
      if ( dependency.lagUnit == null || dependency.lagUnit == Unit.DAYS && dependency.lag100ths != 0 )
        throw new IllegalArgumentException(
            "Dependency lag unit is missing or needs unsupported equivalent-day advancement" );
      if ( dependency.lag100ths > 0 && ( dependency.lagUnit == Unit.SECONDS || dependency.lagUnit == Unit.MINUTES
          || dependency.lagUnit == Unit.HOURS ) )
        searches++;
    }
    return searches;
  }

  /************************************* calculateTaskTiming *************************************/
  private void calculateTaskTiming( TaskState state, DateTime limit )
  {
    // preserve fixed inputs even if dependency validation fails
    // retain calculated boundaries only after their constraints validate
    DateTime start = state.m_enteredStart;
    DateTime normalFinish = null;
    DateTime finish = null;
    try
    {
      // assign each calculated boundary only after its complete phase validates
      start = calculateTaskStart( state, limit );
      state.m_startValidated = true;
      normalFinish = calculateNormalFinish( state, start, limit );
      finish = calculateRoundedFinish( state, normalFinish, limit );
    }
    catch ( TaskFailure failure )
    {
      state.m_failure = failure;
    }
    catch ( ArithmeticException failure )
    {
      state.m_failure = new TaskFailure( "Task " + state.m_taskNumber + ": date exceeds the stored range", failure );
    }

    // construct one immutable timing after the task stops; display text never controls scheduling
    String problem = state.m_failure == null ? null : state.m_failure.getMessage();
    state.m_timing = new TaskTiming( start, normalFinish, state.m_startValidated ? null : problem, problem, finish );
  }

  /************************************* calculateTaskResult *************************************/
  private Schedule.TaskResult calculateTaskResult( TaskState state )
  {
    // combine staged timing with any measurable duration, work and warnings
    DateTime start = state.m_timing.getStart();
    DateTime normalFinish = state.m_timing.getEnd();
    DateTime finish = state.m_timing.getRoundedEnd();
    Unit unit = state.m_duration.getUnit();
    Double duration = null;
    if ( state.m_startValidated && finish != null )
      try
      {
        duration = switch ( unit )
        {
          case SECONDS -> m_calendar.workingMillisBetween( start, finish ) / 1_000.0;
          case MINUTES -> m_calendar.workingMillisBetween( start, finish ) / 60_000.0;
          case HOURS -> m_calendar.workingMillisBetween( start, finish ) / 3_600_000.0;
          case DAYS -> m_calendar.equivalentDaysBetween( start, finish );
          case WEEKS, MONTHS, YEARS -> null;
        };
      }
      catch ( TaskFailure failure )
      {
        // keep completed dates and warnings when only the duration measurement ran out of visits
        state.m_failure = failure;
      }

    // assignment absence proves both work measures are zero even when dates remain unavailable
    var values = new TaskCalculatedValues( duration, duration == null ? null : unit, 0.0, 0.0 );
    return new Schedule.TaskResult( state.m_timing, values,
        calculateWarnings( state.m_startValidated ? start : null, normalFinish, finish, state.m_deadline ) );
  }

  /************************************* calculateProjectResult **********************************/
  Schedule.TaskResult calculateProjectResult( DateTime limit, TimeSpan rounding, DateTime deadline )
  {
    // derive the project span and quantities from the staged ordinary tasks
    DateTime start = null;
    DateTime normalFinish = null;
    boolean missingStart = false;
    boolean missingFinish = false;
    for ( TaskState state : m_orderedTasks )
    {
      // a retained fixed input may be visible even when its scheduling bounds failed
      DateTime taskStart = state.m_timing.getStart();
      if ( !state.m_startValidated )
        missingStart = true;
      else if ( start == null || taskStart.toSerialMilliseconds() < start.toSerialMilliseconds() )
        start = taskStart;

      // use child scheduled finishes so project rounding is applied to the rounded child span
      DateTime taskFinish = state.m_timing.getRoundedEnd();
      if ( taskFinish == null )
        missingFinish = true;
      else if ( normalFinish == null || taskFinish.toSerialMilliseconds() > normalFinish.toSerialMilliseconds() )
        normalFinish = taskFinish;
    }

    String startStatus = null;
    String endStatus = null;
    if ( missingStart )
    {
      start = null;
      startStatus = "Project requires all task starts to be validated";
    }
    if ( missingFinish )
    {
      normalFinish = null;
      endStatus = "Project requires all scheduled task finishes";
    }
    if ( m_orderedTasks.isEmpty() )
    {
      startStatus = "Project has no scheduled tasks";
      endStatus = startStatus;
    }

    DateTime finish = null;
    if ( normalFinish != null )
    {
      try
      {
        DateTime rounded = EndRounding.roundUp( normalFinish, rounding );
        if ( rounded.toSerialMilliseconds() <= limit.toSerialMilliseconds() )
          finish = rounded;
        else
          endStatus = "Project rounded finish " + rounded + " is after calculation limit " + limit;
      }
      catch ( ArithmeticException failure )
      {
        endStatus = "Project rounded finish exceeds the stored date range";
      }
    }

    // measure the project span in equivalent days, independent of the stored ordinary target
    Double duration = null;
    if ( start != null && finish != null )
      try
      {
        duration = m_calendar.equivalentDaysBetween( start, finish );
      }
      catch ( TaskFailure failure )
      {
        // the visit limit has recorded the partial reason; keep both validated project dates
      }
    var values = new TaskCalculatedValues( duration, duration == null ? null : Unit.DAYS, 0.0, 0.0 );
    var timing = new TaskTiming( start, normalFinish, startStatus, endStatus, finish );
    return new Schedule.TaskResult( timing, values, calculateWarnings( start, normalFinish, finish, deadline ) );
  }

  /*************************************** calculateWarnings *************************************/
  private static Set<TaskWarning> calculateWarnings( DateTime start, DateTime normalFinish, DateTime finish,
      DateTime deadline )
  {
    // report zero work and missed deadlines for the known date bounds
    boolean zeroWork = start != null && normalFinish != null
        && normalFinish.toSerialMilliseconds() > start.toSerialMilliseconds();
    boolean deadlineExceeded = finish != null && deadline != null
        && finish.toSerialMilliseconds() > deadline.toSerialMilliseconds();
    if ( zeroWork )
      return deadlineExceeded ? Set.of( TaskWarning.ZERO_WORK, TaskWarning.DEADLINE_EXCEEDED )
          : Set.of( TaskWarning.ZERO_WORK );
    return deadlineExceeded ? Set.of( TaskWarning.DEADLINE_EXCEEDED ) : Set.of();
  }

  /************************************* calculateTaskStart **************************************/
  private DateTime calculateTaskStart( TaskState state, DateTime limit )
  {
    // keep an ASAP candidate private until every supported predecessor bound validates
    DateTime candidate = state.m_enteredStart == null ? m_planStart : state.m_enteredStart;
    if ( state.m_predecessors == null )
      return candidate;

    for ( Dependency dependency : state.m_predecessors )
    {
      TaskState predecessor = m_statesByTask.get( dependency.task );
      if ( dependency.type == DependencyType.SS )
      {
        // an entered start may be invalid; later duration or rounding failures leave a validated start usable
        if ( !predecessor.m_startValidated )
          throw new TaskFailure( "Task " + state.m_taskNumber + ": predecessor start not validated for SS on task "
              + predecessor.m_taskNumber );
      }
      else
      {
        // FS needs scheduled F; a known start or normal finish cannot replace a missing rounded finish
        if ( predecessor.m_timing.getRoundedEnd() == null )
          throw new TaskFailure( "Task " + state.m_taskNumber + ": predecessor rounded end unavailable for FS on task "
              + predecessor.m_taskNumber );
      }
      DateTime bound = DependencyBounds.calculateRequiredDate( dependency, predecessor.m_timing.getStart(),
          predecessor.m_timing.getRoundedEnd(), m_calendar, limit );
      if ( bound == null )
        throw new TaskFailure( "Task " + state.m_taskNumber + ": " + dependency.type + " bound from task "
            + predecessor.m_taskNumber + " was not reached by calculation limit " + limit );
      if ( bound.toSerialMilliseconds() > candidate.toSerialMilliseconds() )
      {
        if ( state.m_enteredStart != null )
          throw new TaskFailure( "Task " + state.m_taskNumber + ": entered start " + state.m_enteredStart
              + " conflicts with " + dependency.type + " on task " + predecessor.m_taskNumber
              + "; required start is at or after " + bound );
        candidate = bound;
      }
    }
    return candidate;
  }

  /************************************ calculateNormalFinish ************************************/
  private DateTime calculateNormalFinish( TaskState state, DateTime start, DateTime limit )
  {
    // retain normal completion independently from the later rounding phase
    DateTime candidateFinish;
    if ( state.m_duration.getUnit() == Unit.DAYS )
    {
      // reconstruct entered hundredths once; day weights determine progress rather than a fixed hours-per-day value.
      int quantity100ths = (int) Math.rint( state.m_duration.getNumber() * 100 );
      try
      {
        candidateFinish = m_calendar.advanceEquivalentDays( start, quantity100ths, limit );
      }
      catch ( Calendar.EquivalentDayPrecisionException failure )
      {
        // keep this documented precision limit local without hiding invalid arguments or other implementation errors
        throw new TaskFailure( "Task " + state.m_taskNumber + ": " + failure.getMessage(), failure );
      }
    }
    else if ( state.m_durationMillis >= 0 )
      candidateFinish = m_calendar.advanceWorkingMillis( start, state.m_durationMillis, Direction.FORWARD, limit );
    else
      candidateFinish = ElapsedDateShift.shift( start, state.m_duration );
    if ( candidateFinish == null || candidateFinish.toSerialMilliseconds() > limit.toSerialMilliseconds() )
      throw new TaskFailure(
          "Task " + state.m_taskNumber + ": duration target was not reached by calculation limit " + limit );
    return candidateFinish;
  }

  /*********************************** calculateRoundedFinish ************************************/
  private static DateTime calculateRoundedFinish( TaskState state, DateTime normalFinish, DateTime limit )
  {
    // a rounded finish becomes available to FS successors only after its horizon check succeeds
    DateTime roundedFinish = EndRounding.roundUp( normalFinish, state.m_rounding );
    if ( roundedFinish.toSerialMilliseconds() > limit.toSerialMilliseconds() )
      throw new TaskFailure(
          "Task " + state.m_taskNumber + ": rounded finish " + roundedFinish + " is after calculation limit " + limit );
    return roundedFinish;
  }

  /****************************************** orderTasks *****************************************/
  private static List<TaskState> orderTasks( Tasks tasks, int taskCount, IdentityHashMap<Task, TaskState> statesByTask )
  {
    // order nonblank tasks by predecessor readiness, descending priority and ascending task number
    // graph readiness does not establish that the predecessor dates are available
    List<TaskState> states = createTaskStates( tasks, taskCount, statesByTask );
    linkTaskStates( states, statesByTask );

    // queue graph-ready tasks by descending priority and then ascending task index
    var ready = new PriorityQueue<TaskState>( Math.max( 1, taskCount ), STATE_ORDER );
    for ( TaskState state : states )
      if ( state.m_incoming == 0 )
        ready.add( state );

    // remove each best graph-ready task and release its successors
    var ordered = new ArrayList<TaskState>( taskCount );
    while ( !ready.isEmpty() )
    {
      TaskState state = ready.remove();
      ordered.add( state );

      if ( state.m_successors != null )
        for ( TaskState successor : state.m_successors )
          if ( --successor.m_incoming == 0 )
            ready.add( successor );
    }

    // any unprocessed tasks form a circular dependency
    if ( ordered.size() != taskCount )
      throw new IllegalStateException( "Circular task dependency" );

    return ordered;
  }

  /************************************** createTaskStates ***************************************/
  private static List<TaskState> createTaskStates( Tasks tasks, int taskCount,
      IdentityHashMap<Task, TaskState> statesByTask )
  {
    // create scheduling states for non-blank tasks, excluding the overall-project task
    var states = new ArrayList<TaskState>( taskCount );

    for ( int index = 1; index < tasks.size(); index++ )
    {
      Task task = tasks.get( index );
      if ( !task.isBlank() )
      {
        TaskState state = new TaskState( task, index );
        if ( task == tasks.get( 0 ) || statesByTask.putIfAbsent( task, state ) != null )
          throw new IllegalStateException( "Task object is repeated at row " + index );
        states.add( state );
      }
    }

    return states;
  }

  /*************************************** linkTaskStates ****************************************/
  private static void linkTaskStates( List<TaskState> states, IdentityHashMap<Task, TaskState> statesByTask )
  {
    // capture the same predecessor links used to build incoming counts and successor links
    // all states must exist before linking so predecessors can appear later in the task list
    for ( TaskState state : states )
    {
      var predecessors = state.m_task.getPredecessors();
      if ( predecessors == null || predecessors.size() == 0 )
        continue;

      state.m_predecessors = new Dependency[predecessors.size()];
      for ( int index = 0; index < state.m_predecessors.length; index++ )
      {
        var dependency = predecessors.get( index );
        TaskState predecessor = dependency == null ? null : statesByTask.get( dependency.task );
        if ( predecessor == null )
          throw new IllegalStateException( "Invalid predecessor for task " + state.m_taskNumber );

        state.m_predecessors[index] = dependency;

        // allocate successor storage only for tasks that need it
        if ( predecessor.m_successors == null )
          predecessor.m_successors = new ArrayList<>( 2 );
        predecessor.m_successors.add( state );
        state.m_incoming++;
      }
    }
  }

}
