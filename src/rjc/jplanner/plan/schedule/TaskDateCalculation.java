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
import java.util.TreeSet;
import java.util.function.Function;

import rjc.jplanner.plan.Plan;
import rjc.jplanner.plan.TimeSpan;
import rjc.jplanner.plan.TimeSpan.Unit;
import rjc.jplanner.plan.calendars.Calendar;
import rjc.jplanner.plan.calendars.WorkingCalendar;
import rjc.jplanner.plan.days.DayType;
import rjc.jplanner.plan.days.DayType.Direction;
import rjc.jplanner.plan.days.WorkPeriod;
import rjc.jplanner.plan.resources.Resource;
import rjc.jplanner.plan.tasks.Dependency;
import rjc.jplanner.plan.tasks.Dependency.DependencyType;
import rjc.jplanner.plan.tasks.Task;
import rjc.jplanner.plan.tasks.TaskCalculatedValues;
import rjc.jplanner.plan.tasks.TaskResources;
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
  private static final int                         MAX_DATE_TASKS          = 1_000;                   // task limit
  private static final long                        MAX_CALENDAR_WORK       = 1_000_000;               // visit limit
  private static final int                         MAX_INTERVAL_WORK       = 1_000_000;               // concurrent allocation measurement limit

  private static final Comparator<TaskState>       STATE_ORDER             = Comparator
      .comparingInt( ( TaskState state ) -> state.m_priority ).reversed()
      .thenComparingInt( state -> state.m_taskNumber );                                               // precedence among eligible tasks
  private static final Comparator<NamedAssignment> ASSIGNMENT_ORDER        = Comparator
      .comparing( assignment -> assignment.m_task, STATE_ORDER );                                     // same precedence on every resource

  private final DateTime                           m_planStart;                                       // plan default start captured for this invocation
  private final WorkingCalendar                    m_calendar;                                        // validated project calendar
  private final IdentityHashMap<Task, TaskState>   m_statesByTask;                                    // task identity lookup for graph and dates
  private final List<TaskState>                    m_orderedTasks;                                    // dependency-ready priority order
  private final List<NamedResource>                m_namedResources;                                  // active resource requests in plan order
  private final Resource                           m_unassigned;                                      // resource zero for the allocation store
  private final int                                m_maxPeriods;                                      // largest referenced day-type period count
  private final long                               m_calendarSearches;                                // bounded searches required by supported inputs
  private final long                               m_baseWork;                                        // row, dependency and calendar configuration visits
  private final boolean                            m_countCalendarWork;                               // per-date accounting for automatic runs
  private long                                     m_remainingDates        = MAX_CALENDAR_WORK;       // shared calendar-date visits remaining
  private int                                      m_remainingIntervalWork = MAX_INTERVAL_WORK;       // allocation measurements remaining
  private String                                   m_calculationLimitReason;                          // first refused date visit or interval measurement
  private AdmittedCalculation<?>                   m_admission;                                       // current validated calculation, if any
  private boolean                                  m_calculationStarted;                              // staged task state has been used
  private AllocationStore                          m_allocations           = AllocationStore.empty(); // finalised intervals for this staged result

  // staged results, measured intervals and the first expected failure from the same pass
  record StagedResults<T>( Map<Task, T> results, IllegalArgumentException firstFailure, AllocationStore allocations )
  {
  }

  // captured settings and requests for one physical resource
  private record NamedResource( Resource resource, Calendar calendar, long start, long end, double capacity,
      List<NamedAssignment> assignments )
  {
  }

  // capacity and current interval for one task-resource pair
  private static final class NamedAssignment
  {
    private final TaskState m_task;                     // task borrowing capacity from this resource
    private final double    m_cap;                      // assignment maximum after applying the physical limit
    private double          m_allocation;               // current or held quantity
    private int             m_row    = -1;              // most recent interval in the builder
    private long            m_end;                      // exclusive end of the most recent interval
    private double          m_rowQuantity;              // occupied quantity in the most recent interval
    private double          m_dayRate;                  // equivalent-day weight per millisecond in the most recent interval
    private boolean         m_held;                     // most recent interval occupies capacity through rounding
    private final WorkTotal m_credit = new WorkTotal(); // accumulated credits in the most recent interval

    /*************************************** constructor *****************************************/
    private NamedAssignment( TaskState task, double cap )
    {
      // capture the requesting task and this resource's independent quantity cap
      m_task = task;
      m_cap = cap;
    }

    /*************************************** recordInterval ***************************************/
    private void recordInterval( AllocationStore.Builder builder, Resource resource, long start, long end,
        double productiveMillis, DayType day, boolean held )
    {
      // extend unchanged usage across incidental boundaries and isolate clipped or non-productive usage
      double workMillis = productiveMillis * m_allocation;
      double weight = day.getEquivalentDayHundredths() / 100.0;
      double workDays = productiveMillis / day.getWorkingMillis() * weight * m_allocation;
      double rate = held ? 0.0 : weight / day.getWorkingMillis();
      if ( m_row >= 0 && m_end == start && m_rowQuantity == m_allocation && m_dayRate == rate && m_held == held
          && ( held || productiveMillis == end - start ) )
      {
        m_credit.add( workMillis, workDays );
        builder.updateProgress( m_row, end, m_credit.m_millis, m_credit.m_days );
      }
      else
      {
        m_credit.reset( workMillis, workDays );
        m_row = builder.addInterval( m_task.m_task, resource, start, end, m_allocation, workMillis, workDays );
        m_rowQuantity = m_allocation;
        m_dayRate = rate;
        m_held = held;
      }
      m_end = end;
    }
  }

  // changes to a task's claim on a resource at a scheduling boundary
  private enum ResourceChange
  {
    START, HOLD, RELEASE
  }

  // resource timeline boundary shared by all events at the same instant
  private record ResourceEvent( long instant, NamedAssignment assignment, ResourceChange change )
  {
  }

  // compensated work totals across resource changes and working dates
  private static final class WorkTotal
  {
    private double m_millis;           // credited resource-milliseconds
    private double m_millisCorrection; // rounding error from the previous millisecond addition
    private double m_days;             // credited equivalent resource-days
    private double m_daysCorrection;   // rounding error from the previous day addition

    /****************************************** reset *********************************************/
    private void reset( double millis, double days )
    {
      // start a new accumulated interval with its first measured credit
      m_millis = millis;
      m_days = days;
      m_millisCorrection = 0.0;
      m_daysCorrection = 0.0;
    }

    /******************************************* add **********************************************/
    private void add( double millis, double days )
    {
      // add measured credits without repeatedly losing small contributions
      double adjustedMillis = millis - m_millisCorrection;
      double nextMillis = m_millis + adjustedMillis;
      m_millisCorrection = ( nextMillis - m_millis ) - adjustedMillis;
      m_millis = nextMillis;

      double adjustedDays = days - m_daysCorrection;
      double nextDays = m_days + adjustedDays;
      m_daysCorrection = ( nextDays - m_days ) - adjustedDays;
      m_days = nextDays;
    }
  }

  // admission fixes the horizon and the type of results the pass will produce
  final class AdmittedCalculation<T>
  {
    private final DateTime               m_limit;      // validated calculation horizon
    private final boolean                m_quantities; // stage quantities and allocation intervals
    private final Function<TaskState, T> m_stageTask;  // produces the requested result for each task

    /*************************************** constructor *****************************************/
    private AdmittedCalculation( DateTime limit, boolean quantities, Function<TaskState, T> stageTask )
    {
      // capture which results to calculate within the admitted horizon
      m_limit = limit;
      m_quantities = quantities;
      m_stageTask = stageTask;
    }

    /***************************************** calculate *****************************************/
    StagedResults<T> calculate()
    {
      // calculate admitted timings and stage the requested results once
      if ( m_admission != this )
        throw new IllegalStateException( "Date calculation is no longer admitted" );

      // consume admission before traversal so a failed pass cannot be retried with used task state
      m_admission = null;
      m_calculationStarted = true;

      // duration dates are independent of allocations; all reliable windows must be known before sharing capacity
      if ( m_quantities && !m_namedResources.isEmpty() )
      {
        for ( TaskState state : m_orderedTasks )
          calculateTaskTiming( state, m_limit );
        m_allocations = stageAllocations( m_limit );
      }

      // preserve task identity and retain independent results after expected failures
      var results = new IdentityHashMap<Task, T>( m_orderedTasks.size() );
      TaskFailure firstFailure = null;
      for ( TaskState state : m_orderedTasks )
      {
        if ( state.m_timing == null )
          calculateTaskTiming( state, m_limit );
        results.put( state.m_task, m_stageTask.apply( state ) );
        if ( firstFailure == null )
          firstFailure = state.m_failure;
      }
      return new StagedResults<>( Collections.unmodifiableMap( results ), firstFailure, m_allocations );
    }
  }

  // dependency links, captured inputs and staged timing for one task in this invocation
  private static class TaskState
  {
    private final Task           m_task;                 // original task identity
    private final int            m_taskNumber;           // task number captured for this run
    private final int            m_priority;             // priority captured for this run
    private Dependency[]         m_predecessors;         // captured predecessor links in input order
    private int                  m_incoming;             // predecessors still awaiting graph processing
    private ArrayList<TaskState> m_successors;           // tasks released by graph processing
    private TimeSpan             m_duration;             // validated target for a duration task
    private TimeSpan             m_rounding;             // validated optional end rounding
    private DateTime             m_enteredStart;         // fixed start, or null for ASAP
    private DateTime             m_enteredFinish;        // fixed normal finish, or null for duration tasks
    private DateTime             m_deadline;             // warning deadline captured for quantity staging
    private int                  m_resourceSearches;     // positive named assignments measured during staging
    private int                  m_measuredResources;    // assigned resource windows fully covered by the attempt
    private DateTime             m_workEnd;              // normal finish or horizon known to precede it
    private double               m_finishFraction = 1.0; // productive fraction of the final represented millisecond
    private boolean              m_startValidated;       // start satisfies this task's supported dependency bounds
    private long                 m_durationMillis;       // working-millisecond target, or -1 for another duration basis
    private TaskTiming           m_timing;               // staged dates, never applied by date calculation
    private TaskFailure          m_failure;              // expected calculation failure or unavailable required bound

    /*************************************** constructor *****************************************/
    private TaskState( Task task, int index )
    {
      // capture task identity, list position and priority for one dependency-ordering pass
      m_task = task;
      m_taskNumber = index;
      m_priority = task.getPriority();
    }

    /********************************** getCalculatedDurationUnit ********************************/
    private Unit getCalculatedDurationUnit()
    {
      // measure fixed periods in equivalent days and duration tasks in their target unit
      return m_enteredFinish == null ? m_duration.getUnit() : Unit.DAYS;
    }

    /*************************************** isClippedFinish **************************************/
    private boolean isClippedFinish( long end )
    {
      // identify the represented completion boundary where the last millisecond earns fractional credit
      return m_finishFraction < 1.0 && end == m_workEnd.toSerialMilliseconds();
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
    this( plan, false, false );
  }

  /***************************************** constructor *****************************************/
  TaskDateCalculation( Plan plan, boolean countCalendarWork, boolean measureAssignedWork )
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
    if ( plan.getDayTypes().size() > MAX_CALENDAR_WORK )
      throw new IllegalArgumentException( "Day type configuration exceeds the date calculation workload limit" );
    var ownedDays = new IdentityHashMap<DayType, Boolean>();
    for ( DayType day : plan.getDayTypes() )
      if ( day != null )
        ownedDays.put( day, Boolean.TRUE );
    Calendar calendar = plan.getDefaultCalendar();
    int maxPeriods = validateCalendar( plan, calendar, ownedDays, "Project default calendar" );
    // charge each date lookup to this run, including repeated visits when measuring the project span
    m_calendar = countCalendarWork ? date -> visitCalendarDate( calendar, date ) : calendar;

    m_statesByTask = new IdentityHashMap<>( taskCount );
    m_orderedTasks = orderTasks( tasks, taskCount, m_statesByTask );

    // capture supported inputs and count bounded calendar searches
    var namedResources = new IdentityHashMap<Resource, NamedResource>();
    Set<Calendar> validatedCalendars = Collections.newSetFromMap( new IdentityHashMap<>() );
    validatedCalendars.add( calendar );
    long calendarWork = (long) calendar.getNormals().size() + calendar.getExceptions().size();
    long searches = 0;
    long edges = 0;
    long assignmentCount = 0;
    for ( TaskState state : m_orderedTasks )
    {
      try
      {
        searches += prepareTask( state, measureAssignedWork );
        if ( state.m_task.getValue( Task.FIELD.Resources.ordinal() ) instanceof TaskResources assignments )
        {
          var seen = Collections.newSetFromMap( new IdentityHashMap<Resource, Boolean>() );
          assignmentCount += assignments.size();
          if ( assignmentCount > MAX_CALENDAR_WORK )
            throw new IllegalArgumentException( "Resource assignment configuration exceeds the workload limit" );

          for ( TaskResources.Assignment assignment : assignments.assignments() )
          {
            Resource resource = resolveNamedResource( plan, assignment.tag() );
            // a name and initials can resolve to the same physical resource
            if ( !seen.add( resource ) )
              throw new IllegalArgumentException(
                  "Assignments must name distinct resources: '" + assignment.tag() + "'" );

            NamedResource named = namedResources.computeIfAbsent( resource,
                match -> prepareResource( plan, match, assignment.tag() ) );
            double cap = assignment.allAvailable() ? named.capacity()
                : Math.min( named.capacity(), assignment.quantity() );
            if ( cap > 0.0 )
            {
              named.assignments().add( new NamedAssignment( state, cap ) );
              state.m_resourceSearches++;
            }

            Calendar resourceCalendar = named.calendar();
            if ( validatedCalendars.add( resourceCalendar ) )
            {
              calendarWork += (long) resourceCalendar.getNormals().size() + resourceCalendar.getExceptions().size();
              if ( calendarWork + plan.getDayTypes().size() > MAX_CALENDAR_WORK )
                throw new IllegalArgumentException( "Resource calendar configuration exceeds the workload limit" );
              maxPeriods = Math.max( maxPeriods, validateCalendar( plan, resourceCalendar, ownedDays,
                  "Resource calendar '" + resourceCalendar.getName() + "'" ) );
            }
          }
        }
      }
      catch ( IllegalArgumentException failure )
      {
        throw new IllegalArgumentException( "Task " + state.m_taskNumber + ": " + failure.getMessage(), failure );
      }
      edges += state.m_predecessors == null ? 0 : state.m_predecessors.length;
    }

    // capture plan order once so interval ordering and totals are independent of assignment order
    m_namedResources = new ArrayList<>();
    if ( !namedResources.isEmpty() )
      for ( int row = 1; row < plan.getResources().size(); row++ )
      {
        NamedResource named = namedResources.remove( plan.getResource( row ) );
        if ( named != null && !named.assignments().isEmpty() )
          m_namedResources.add( named );
      }
    if ( !namedResources.isEmpty() )
      throw new IllegalArgumentException( "An assigned resource does not belong to this plan" );
    m_unassigned = m_namedResources.isEmpty() ? null : plan.getResource( 0 );

    // admit graph and calendar configuration work before any date searches
    m_maxPeriods = maxPeriods;
    m_calendarSearches = searches;
    m_baseWork = (long) tasks.size() + edges + plan.getDayTypes().size() + calendarWork + assignmentCount;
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
      if ( m_calculationLimitReason == null )
        m_calculationLimitReason = String.format( Locale.ROOT,
            "Calculation limit reached after %,d calendar date visits", MAX_CALENDAR_WORK );
      throw new TaskFailure( m_calculationLimitReason );
    }
    m_remainingDates--;
    return calendar.getDayType( date );
  }

  /*********************************** getCalculationLimitReason *********************************/
  String getCalculationLimitReason()
  {
    // report whether the attempt reached a run-wide calculation limit
    return m_calculationLimitReason;
  }

  /************************************* reserveIntervalWork *************************************/
  private void reserveIntervalWork( int count )
  {
    // bound work and storage even when a single calendar visit serves many concurrent assignments
    if ( count > m_remainingIntervalWork )
    {
      if ( m_calculationLimitReason == null )
        m_calculationLimitReason = String.format( Locale.ROOT,
            "Calculation limit reached after %,d allocation interval measurements",
            MAX_INTERVAL_WORK - m_remainingIntervalWork );
      m_remainingIntervalWork = 0;
      throw new TaskFailure( m_calculationLimitReason );
    }
    m_remainingIntervalWork -= count;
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
    var admission = new AdmittedCalculation<>( limit, quantities, stageTask );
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

      // budget duration and resource work measurement even when a task might fail or finish at its start
      if ( quantities )
      {
        Unit unit = state.getCalculatedDurationUnit();
        if ( unit == Unit.SECONDS || unit == Unit.MINUTES || unit == Unit.HOURS || unit == Unit.DAYS )
          searches++;
        searches += state.m_resourceSearches;
      }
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

  /**************************************** validateCalendar *************************************/
  private static int validateCalendar( Plan plan, Calendar calendar, IdentityHashMap<DayType, Boolean> ownedDays,
      String label )
  {
    // validate calendar ownership and structure, returning the largest work-period count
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
      throw new IllegalArgumentException( label + " is missing or does not belong to this plan" );
    if ( calendar.getAnchor() == null || calendar.getNormals().isEmpty() || calendar.getNormals().size() > 99 )
      throw new IllegalArgumentException( label + " has an invalid anchor or cycle" );
    if ( (long) plan.getDayTypes().size() + calendar.getNormals().size()
        + calendar.getExceptions().size() > MAX_CALENDAR_WORK )
      throw new IllegalArgumentException( label + " configuration exceeds the date calculation workload limit" );

    int maxPeriods = 0;
    for ( DayType day : calendar.getNormals() )
    {
      if ( day == null || !ownedDays.containsKey( day ) )
        throw new IllegalArgumentException( label + " cycle has a missing or foreign day type" );
      maxPeriods = Math.max( maxPeriods, day.getWorkPeriods().size() );
    }
    for ( var exception : calendar.getExceptions().entrySet() )
    {
      DayType day = exception.getValue();
      if ( exception.getKey() == null || day == null || !ownedDays.containsKey( day ) )
        throw new IllegalArgumentException( label + " exception has a missing date or foreign day type" );
      maxPeriods = Math.max( maxPeriods, day.getWorkPeriods().size() );
    }
    return maxPeriods;
  }

  /***************************************** prepareTask *****************************************/
  private static int prepareTask( TaskState state, boolean measureAssignedWork )
  {
    // validate supported task inputs, capture calculation values and count bounded calendar searches
    Task task = state.m_task;
    if ( task.getIndent() != 0 )
      throw new IllegalArgumentException( "Outline tasks are not supported in date calculation" );
    TaskType type = task.getTaskType();
    if ( type != TaskType.ASAP_FIXED_DURATION && type != TaskType.START_ON_DURATION && type != TaskType.FIXED_PERIOD )
      throw new IllegalArgumentException(
          "Only ASAP-duration, Start-on-duration and Fixed period tasks are supported in date calculation" );
    if ( task.getValue( Task.FIELD.Resources.ordinal() ) != null )
    {
      if ( !measureAssignedWork )
        throw new IllegalArgumentException( "Resource assignments are not supported in date calculation" );
      if ( type == TaskType.FIXED_PERIOD )
        throw new IllegalArgumentException( "Resource assignments require a duration task" );
    }
    if ( task.getPriority() < 0 || task.getPriority() > 999 )
      throw new IllegalArgumentException( "Priority must be between 0 and 999" );

    // only duration targets may need a calendar search to establish the normal finish
    int searches = 0;
    if ( type != TaskType.FIXED_PERIOD )
    {
      state.m_duration = TimeSpan.parse( task.getValue( Task.FIELD.Duration.ordinal() ) );
      if ( state.m_duration == null )
        throw new IllegalArgumentException( "Duration is required" );
      if ( state.m_duration.getQuantity() == 0 )
        state.m_durationMillis = 0;
      else
        state.m_durationMillis = switch ( state.m_duration.getUnit() )
        {
          case SECONDS, MINUTES, HOURS -> IntervalProgress.toTargetMillis( state.m_duration );
          case DAYS, WEEKS, MONTHS, YEARS -> -1;
        };
      if ( state.m_durationMillis > 0 || state.m_duration.getUnit() == Unit.DAYS && state.m_duration.getQuantity() > 0 )
        searches++;
    }

    state.m_rounding = TimeSpan.parse( task.getValue( Task.FIELD.Rounding.ordinal() ) );
    state.m_deadline = (DateTime) task.getValue( Task.FIELD.Deadline.ordinal() );
    if ( state.m_rounding != null && state.m_rounding.getQuantity() == 0 )
      throw new IllegalArgumentException( "End rounding must be positive or absent" );
    if ( type.hasFixedStart() )
    {
      TaskTiming timing = task.getTiming();
      state.m_enteredStart = timing.getStart();
      if ( state.m_enteredStart == null )
        throw new IllegalArgumentException(
            type == TaskType.FIXED_PERIOD ? "Fixed period start is required" : "Start-on date is required" );
      if ( type == TaskType.FIXED_PERIOD )
      {
        state.m_enteredFinish = timing.getEnd();
        if ( state.m_enteredFinish == null )
          throw new IllegalArgumentException( "Fixed period end is required" );

        // compare instants while preserving the entered notation for equivalent midnight values
        if ( state.m_enteredFinish.toSerialMilliseconds() < state.m_enteredStart.toSerialMilliseconds() )
          throw new IllegalArgumentException(
              "Fixed period end " + state.m_enteredFinish + " is before its start " + state.m_enteredStart );
      }
    }

    return searches + prepareDependencies( state.m_predecessors );
  }

  /************************************* resolveNamedResource ************************************/
  private static Resource resolveNamedResource( Plan plan, String tag )
  {
    // resolve a direct reference; a singleton group is still a group assignment
    var matches = plan.getResources().findByTag( tag );
    if ( matches.size() != 1 )
      throw new IllegalArgumentException( "Assignment '" + tag + "' must match one named resource" );
    Resource resource = matches.getFirst();
    if ( !tag.equals( resource.getInitials() ) && !tag.equals( resource.getValue( Resource.FIELD.Name.ordinal() ) ) )
      throw new IllegalArgumentException( "Assignment '" + tag + "' must name a resource by initials or name" );
    return resource;
  }

  /*************************************** prepareResource ***************************************/
  private static NamedResource prepareResource( Plan plan, Resource resource, String tag )
  {
    // capture this resource's availability, effective calendar and physical capacity once
    long start = resource.getStart().toSerialMilliseconds();
    long end = resource.getEnd().toSerialMilliseconds();
    // the stored end date is inclusive, so its 24:00 must follow the start's 00:00
    if ( end <= start )
      throw new IllegalArgumentException( "Resource '" + tag + "' availability end is before its start" );
    double available = resource.getAvailable();
    if ( !Double.isFinite( available ) || available < 0.0 || available > 99_999.99 )
      throw new IllegalArgumentException( "Resource '" + tag + "' available quantity must be finite and in range" );

    Calendar calendar = resource.getCalendar();
    if ( calendar == null )
      calendar = plan.getDefaultCalendar();
    return new NamedResource( resource, calendar, start, end, available, new ArrayList<>() );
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
    // preserve fixed inputs on failure and retain calculated dates only after validation
    DateTime start = state.m_enteredStart;
    DateTime normalFinish = state.m_enteredFinish;
    DateTime finish = null;
    try
    {
      // assign each calculated boundary only after its complete phase validates
      start = calculateTaskStart( state, limit );
      state.m_startValidated = true;
      normalFinish = calculateNormalFinish( state, start, limit );
      state.m_workEnd = normalFinish;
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
    Unit unit = state.getCalculatedDurationUnit();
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

    // assignment absence or zero capacity establishes zero even if task dates are unavailable
    Double workMillis = 0.0;
    Double workDays = 0.0;
    if ( state.m_resourceSearches > 0 )
    {
      var rows = m_allocations.getAllocations( state.m_task );
      if ( state.m_measuredResources < state.m_resourceSearches && rows.size() == 0 )
      {
        workMillis = null;
        workDays = null;
      }
      else
      {
        // add every measured credit for this task in the same order regardless of assignment entry order
        var total = new WorkTotal();
        for ( int row = 0; row < rows.size(); row++ )
          total.add( rows.getWorkMillis( row ), rows.getWorkDays( row ) );
        workMillis = total.m_millis;
        workDays = total.m_days;
      }
    }
    var values = new TaskCalculatedValues( duration, duration == null ? null : unit, workMillis, workDays );
    Double workForWarnings = state.m_measuredResources == state.m_resourceSearches ? workMillis : null;
    return new Schedule.TaskResult( state.m_timing, values, calculateWarnings( state.m_startValidated ? start : null,
        normalFinish, finish, state.m_deadline, workForWarnings ) );
  }

  /**************************************** stageAllocations **************************************/
  private AllocationStore stageAllocations( DateTime limit )
  {
    // capture plan order for both participant tables and finalise all interval rows once
    List<Task> tasks = m_orderedTasks.stream().filter( state -> state.m_resourceSearches > 0 )
        .sorted( Comparator.comparingInt( state -> state.m_taskNumber ) ).map( state -> state.m_task ).toList();
    var resources = new ArrayList<Resource>( m_namedResources.size() + 1 );
    resources.add( m_unassigned );
    for ( NamedResource resource : m_namedResources )
      resources.add( resource.resource() );

    var builder = new AllocationStore.Builder( tasks, resources );
    for ( NamedResource resource : m_namedResources )
      try
      {
        calculateResourceWork( resource, limit, builder );
      }
      catch ( TaskFailure failure )
      {
        // a work limit leaves the builder's measured intervals intact; later windows can still prove zero work
      }
    return builder.build();
  }

  /************************************ calculateResourceWork ************************************/
  private void calculateResourceWork( NamedResource resource, DateTime limit, AllocationStore.Builder builder )
  {
    // share one physical resource across all validated task windows, including bounded partial work
    var events = new ArrayList<ResourceEvent>();
    for ( NamedAssignment assignment : resource.assignments() )
    {
      TaskState state = assignment.m_task;
      if ( state.m_workEnd == null )
        continue;

      long first = Math.max( state.m_timing.getStart().toSerialMilliseconds(), resource.start() );
      long workEnd = state.m_workEnd.toSerialMilliseconds();
      // when normal completion is unknown, measured partial work stops at the validated boundary
      DateTime finish = state.m_timing.getEnd() == null ? state.m_workEnd : state.m_timing.getRoundedEnd();
      long release = Math.min( ( finish == null ? limit : finish ).toSerialMilliseconds(), resource.end() );
      if ( first >= Math.min( workEnd, release ) )
      {
        // milestones and non-intersecting availability have a known zero work contribution
        state.m_measuredResources++;
        continue;
      }

      events.add( new ResourceEvent( first, assignment, ResourceChange.START ) );
      if ( workEnd < release )
        events.add( new ResourceEvent( workEnd, assignment, ResourceChange.HOLD ) );
      events.add( new ResourceEvent( release, assignment, ResourceChange.RELEASE ) );
    }

    // apply simultaneous changes together; a rounding hold uses the allocation immediately before the boundary
    events.sort( Comparator.comparingLong( ResourceEvent::instant ) );
    var working = new TreeSet<>( ASSIGNMENT_ORDER );
    var held = new TreeSet<>( ASSIGNMENT_ORDER );
    boolean workingAtEnd = false;
    int index = 0;
    while ( index < events.size() )
    {
      long instant = events.get( index ).instant();
      do
      {
        ResourceEvent event = events.get( index++ );
        NamedAssignment assignment = event.assignment();
        switch ( event.change() )
        {
          case START -> working.add( assignment );
          case HOLD -> {
            working.remove( assignment );
            assignment.m_task.m_measuredResources++;
            if ( workingAtEnd && assignment.m_allocation > 0.0 )
              held.add( assignment );
          }
          case RELEASE -> {
            if ( working.remove( assignment ) )
              assignment.m_task.m_measuredResources++;
            held.remove( assignment );
          }
        }
      }
      while ( index < events.size() && events.get( index ).instant() == instant );

      workingAtEnd = index < events.size() && ( !working.isEmpty() || !held.isEmpty() )
          && recordResourceWork( resource, instant, events.get( index ).instant(), working, held, builder );
    }
  }

  /************************************** recordResourceWork *************************************/
  private boolean recordResourceWork( NamedResource resource, long first, long last, TreeSet<NamedAssignment> working,
      TreeSet<NamedAssignment> held, AllocationStore.Builder builder )
  {
    // protect existing holds, then assign residual capacity in priority and task-number order
    double remaining = resource.capacity();
    int occupied = held.size();
    for ( NamedAssignment assignment : held )
      remaining = AssignmentAllocator.subtractDown( remaining, Math.min( remaining, assignment.m_allocation ) );
    for ( NamedAssignment assignment : working )
    {
      assignment.m_allocation = Math.min( remaining, assignment.m_cap );
      if ( assignment.m_allocation > 0.0 )
        occupied++;
      remaining = AssignmentAllocator.subtractDown( remaining, assignment.m_allocation );
    }
    if ( occupied == 0 )
      return false;

    // the ranked quantities are constant throughout each working period in this segment
    boolean workingAtEnd = false;
    while ( first < last )
    {
      DateTime position = DateTime.ofSerialMilliseconds( first );
      long midnight = (long) position.getEpochDay() * Time.MILLIS_PER_DAY;
      long dayEnd = Math.min( last, midnight + Time.MILLIS_PER_DAY );
      DayType day = m_countCalendarWork ? visitCalendarDate( resource.calendar(), position.getDate() )
          : resource.calendar().getDayType( position.getDate() );
      for ( WorkPeriod period : day.getWorkPeriods() )
      {
        long start = Math.max( first, midnight + period.getStart().toMillisecondsOfDay() );
        long end = Math.min( dayEnd, midnight + period.getEnd().toMillisecondsOfDay() );
        if ( start >= end )
          continue;
        workingAtEnd = end == last;
        // admit the whole simultaneous measurement before writing any of its intervals
        if ( m_countCalendarWork )
        {
          int intervalWork = occupied;
          if ( workingAtEnd && end - start > 1 )
            for ( NamedAssignment assignment : working )
            {
              if ( assignment.m_allocation == 0.0 )
                break;
              if ( assignment.m_task.isClippedFinish( end ) )
                intervalWork++;
            }
          reserveIntervalWork( intervalWork );
        }

        // record only occupied working time; a rounding hold carries no work credit
        for ( NamedAssignment assignment : held )
          assignment.recordInterval( builder, resource.resource(), start, end, 0.0, day, true );
        for ( NamedAssignment assignment : working )
        {
          // later ranked tasks also have zero allocation once the remaining capacity is spent
          if ( assignment.m_allocation == 0.0 )
            break;
          TaskState state = assignment.m_task;
          if ( workingAtEnd && state.isClippedFinish( end ) )
          {
            long finalMillis = end - 1;
            if ( start < finalMillis )
              assignment.recordInterval( builder, resource.resource(), start, finalMillis, finalMillis - start, day,
                  false );
            assignment.recordInterval( builder, resource.resource(), finalMillis, end, state.m_finishFraction, day,
                false );
          }
          else
            assignment.recordInterval( builder, resource.resource(), start, end, end - start, day, false );
        }
      }
      first = dayEnd;
    }
    return workingAtEnd;
  }

  /************************************* calculateProjectResult **********************************/
  Schedule.TaskResult calculateProjectResult( DateTime limit, TimeSpan rounding, DateTime deadline )
  {
    // derive the project span and quantities from the staged ordinary tasks
    DateTime start = null;
    DateTime normalFinish = null;
    boolean missingStart = false;
    boolean missingFinish = false;
    boolean missingWork = false;
    for ( TaskState state : m_orderedTasks )
    {
      missingWork |= state.m_measuredResources < state.m_resourceSearches;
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
    // every allocation contributes once; keep measured credits when a partial result lacks some task windows
    var work = new WorkTotal();
    for ( int row = 0; row < m_allocations.size(); row++ )
      work.add( m_allocations.getWorkMillis( row ), m_allocations.getWorkDays( row ) );
    boolean workAvailable = !missingWork || m_allocations.size() > 0;
    var values = new TaskCalculatedValues( duration, duration == null ? null : Unit.DAYS,
        workAvailable ? work.m_millis : null, workAvailable ? work.m_days : null );
    var timing = new TaskTiming( start, normalFinish, startStatus, endStatus, finish );
    return new Schedule.TaskResult( timing, values,
        calculateWarnings( start, normalFinish, finish, deadline, missingWork ? null : work.m_millis ) );
  }

  /*************************************** calculateWarnings *************************************/
  private static Set<TaskWarning> calculateWarnings( DateTime start, DateTime normalFinish, DateTime finish,
      DateTime deadline, Double workMillis )
  {
    // report zero work and missed deadlines for the known date bounds
    boolean zeroWork = workMillis != null && workMillis == 0.0 && start != null && normalFinish != null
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
    if ( state.m_enteredFinish != null )
      return state.m_enteredFinish;

    DateTime candidateFinish;
    if ( state.m_duration.getUnit() == Unit.DAYS )
    {
      // day weights determine progress towards the stored hundredths of a day
      int quantity100ths = state.m_duration.getQuantity();
      if ( state.m_resourceSearches == 0 )
        candidateFinish = m_calendar.advanceEquivalentDays( start, quantity100ths, limit );
      else
        candidateFinish = m_calendar.advanceEquivalentDays( start, quantity100ths, limit,
            fraction -> state.m_finishFraction = fraction );
    }
    else if ( state.m_durationMillis >= 0 )
      candidateFinish = m_calendar.advanceWorkingMillis( start, state.m_durationMillis, Direction.FORWARD, limit );
    else
      try
      {
        candidateFinish = ElapsedDateShift.shift( start, state.m_duration );
      }
      catch ( ArithmeticException failure )
      {
        // an elapsed finish beyond the stored range still leaves a valid work window through the horizon
        state.m_workEnd = limit;
        throw failure;
      }
    if ( candidateFinish == null || candidateFinish.toSerialMilliseconds() > limit.toSerialMilliseconds() )
    {
      // a bounded search can establish work up to the horizon without establishing completion
      state.m_workEnd = limit;
      throw new TaskFailure(
          "Task " + state.m_taskNumber + ": duration target was not reached by calculation limit " + limit );
    }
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
