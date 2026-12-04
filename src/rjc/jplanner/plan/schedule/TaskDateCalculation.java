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
import java.util.LinkedHashSet;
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
  private final boolean                            m_hasFixedWork;                                    // shared timeline required by this plan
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
  private record NamedResource( Resource resource, Calendar calendar, long start, long end, int capacity100,
      List<NamedAssignment> assignments )
  {
  }

  // capacity and current interval for one task-resource pair
  private static final class NamedAssignment
  {
    private final TaskState  m_task;                             // task borrowing capacity from this resource
    private final int        m_cap100;                           // assignment maximum in hundredths
    private int              m_allocation100;                    // current or held quantity in hundredths
    private int              m_row            = -1;              // most recent interval in the builder
    private long             m_end;                              // exclusive end of the most recent interval
    private int              m_rowQuantity100;                   // occupied hundredths in the most recent interval
    private double           m_dayRate;                          // equivalent-day weight per millisecond in the most recent interval
    private boolean          m_held;                             // most recent interval occupies capacity through rounding
    private final WorkTotal  m_credit         = new WorkTotal(); // accumulated credits in the most recent interval
    private TimelineResource m_timelineResource;                 // owning resource on the shared timeline
    private long             m_protectedStart = Long.MIN_VALUE;  // first productive instant protected during SS activation

    /*************************************** constructor *****************************************/
    private NamedAssignment( TaskState task, int cap )
    {
      // capture the requesting task and this resource's independent quantity cap
      m_task = task;
      m_cap100 = cap;
    }

    /*************************************** recordInterval ***************************************/
    private void recordInterval( AllocationStore.Builder builder, Resource resource, long start, long end,
        double productiveMillis, DayType day, boolean held )
    {
      // extend unchanged usage across incidental boundaries and isolate clipped or non-productive usage
      double workMillis = productiveMillis * m_allocation100 / 100.0;
      double weight = day.getEquivalentDayHundredths() / 100.0;
      double workDays = workMillis / day.getWorkingMillis() * weight;
      recordCredit( builder, resource, start, end, workMillis, workDays, day, held,
          !held && productiveMillis != end - start );
    }

    /**************************************** recordCredit ****************************************/
    private void recordCredit( AllocationStore.Builder builder, Resource resource, long start, long end,
        double workMillis, double workDays, DayType day, boolean held, boolean clipped )
    {
      // keep clipped work separate from ordinary usage with the same allocation and day rate
      double rate = held ? 0.0 : day.getEquivalentDayHundredths() / 100.0 / day.getWorkingMillis();
      if ( m_row >= 0 && m_end == start && m_rowQuantity100 == m_allocation100 && m_dayRate == rate && m_held == held
          && !clipped )
      {
        m_credit.add( workMillis, workDays );
        builder.updateProgress( m_row, end, m_credit.m_millis, m_credit.m_days );
      }
      else
      {
        m_credit.reset( workMillis, workDays );
        m_row = builder.addInterval( m_task.m_task, resource, start, end, m_allocation100 / 100.0, workMillis,
            workDays );
        m_rowQuantity100 = m_allocation100;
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

  // ordered changes to task and resource state at one instant
  private enum TimelineChange
  {
    STOP_WORK, FINISH, START
  }

  // a task boundary on the shared timeline
  private record TimelineEvent( long instant, TimelineChange change, TaskState task )
  {
  }

  // capacity requests and the current availability segment for a physical resource
  private final class TimelineResource
  {
    private final NamedResource        m_resource;                                         // validated resource settings
    private final Set<NamedAssignment> m_working      = new TreeSet<>( ASSIGNMENT_ORDER ); // contenders in priority order
    private final Set<NamedAssignment> m_held         = new TreeSet<>( ASSIGNMENT_ORDER ); // allocations retained through end rounding
    private DayType                    m_workingDay;                                       // productive day type, or null outside working time
    private long                       m_dayStart     = Long.MIN_VALUE;                    // midnight of the cached calendar date
    private DayType                    m_day;                                              // day type for the cached calendar date
    private long                       m_nextBoundary = Long.MIN_VALUE;                    // end of the current availability segment

    /***************************************** constructor *****************************************/
    private TimelineResource( NamedResource resource )
    {
      // retain the calendar, availability and capacity for this resource
      m_resource = resource;
    }

    /************************************** updateAvailability *************************************/
    private void updateAvailability( long instant )
    {
      // reuse the current segment until a period, date or availability boundary changes it
      if ( instant < m_nextBoundary )
        return;
      m_workingDay = null;
      if ( instant < m_resource.start() )
      {
        m_nextBoundary = m_resource.start();
        return;
      }
      if ( instant >= m_resource.end() )
      {
        m_nextBoundary = Long.MAX_VALUE;
        return;
      }

      DateTime position = DateTime.ofSerialMilliseconds( instant );
      long midnight = (long) position.getEpochDay() * Time.MILLIS_PER_DAY;
      m_nextBoundary = Math.min( midnight + Time.MILLIS_PER_DAY, m_resource.end() );
      // charge automatic runs once per resource calendar date, including days with no working periods
      if ( m_dayStart != midnight )
      {
        Date date = position.getDate();
        m_day = m_countCalendarWork ? visitCalendarDate( m_resource.calendar(), date )
            : m_resource.calendar().getDayType( date );
        m_dayStart = midnight;
      }
      for ( WorkPeriod period : m_day.getWorkPeriods() )
      {
        long start = midnight + period.getStart().toMillisecondsOfDay();
        if ( instant < start )
        {
          m_nextBoundary = Math.min( m_nextBoundary, start );
          break;
        }
        long end = midnight + period.getEnd().toMillisecondsOfDay();
        if ( instant < end )
        {
          m_workingDay = m_day;
          m_nextBoundary = Math.min( m_nextBoundary, end );
          break;
        }
      }
    }

    /****************************************** allocate *******************************************/
    private void allocate( long instant )
    {
      // honour rounding holds and first-millisecond grants before ranking other contenders
      int remaining = m_resource.capacity100();
      for ( NamedAssignment assignment : m_held )
        remaining -= Math.min( remaining, assignment.m_allocation100 );
      for ( NamedAssignment assignment : m_working )
        if ( assignment.m_protectedStart == instant )
          remaining -= Math.min( remaining, assignment.m_allocation100 );

      for ( NamedAssignment assignment : m_working )
        if ( assignment.m_protectedStart != instant )
        {
          assignment.m_allocation100 = m_workingDay == null ? 0 : Math.min( remaining, assignment.m_cap100 );
          remaining -= assignment.m_allocation100;
        }
    }
  }

  // bounded scheduler for plans whose task dates depend on shared resource capacity
  private final class SharedTimeline
  {
    private final DateTime                     m_limit;                                          // admitted calculation horizon
    private final long                         m_lastInstant;                                    // horizon in serial milliseconds
    private final AllocationStore.Builder      m_builder;                                        // committed allocation intervals, or null without resources
    private final PriorityQueue<TimelineEvent> m_events            = new PriorityQueue<>(
        Comparator.comparingLong( TimelineEvent::instant ).thenComparing( TimelineEvent::change )
            .thenComparing( TimelineEvent::task, STATE_ORDER ) );                                // task events ordered by instant and phase
    private final Set<TimelineResource>        m_active            = new LinkedHashSet<>();      // resources with work or holds
    private final Set<TaskState>               m_provisionalStarts = new LinkedHashSet<>();      // starts that rely on this interval committing
    private final List<TaskState>              m_workingTargets    = new ArrayList<>();          // fixed-work tasks with capacity in this interval
    private final Set<TaskState>               m_startingTargets   = new LinkedHashSet<>();      // work tasks granted capacity in the current wave
    private final Set<TaskState>               m_unlockingTargets  = new LinkedHashSet<>();      // grants needed by newly eligible SS successors
    private final Set<TaskState>               m_trialSuccessors   = new LinkedHashSet<>();      // successors to check against the current grants

    /***************************************** constructor *****************************************/
    private SharedTimeline( DateTime limit )
    {
      // bind requests and count the actual start and finish signals each task needs
      m_limit = limit;
      m_lastInstant = limit.toSerialMilliseconds();
      m_builder = m_namedResources.isEmpty() ? null : createAllocationBuilder();
      for ( NamedResource named : m_namedResources )
      {
        var resource = new TimelineResource( named );
        for ( NamedAssignment assignment : named.assignments() )
        {
          TaskState state = assignment.m_task;
          assignment.m_timelineResource = resource;
          if ( state.m_timelineAssignments == null )
            state.m_timelineAssignments = new ArrayList<>();
          state.m_timelineAssignments.add( assignment );
        }
      }

      for ( TaskState state : m_orderedTasks )
        if ( state.m_predecessors != null )
          for ( Dependency dependency : state.m_predecessors )
          {
            TaskState predecessor = m_statesByTask.get( dependency.task );
            if ( dependency.type == DependencyType.SS )
            {
              if ( predecessor.m_startSuccessors == null )
                predecessor.m_startSuccessors = new ArrayList<>();
              predecessor.m_startSuccessors.add( state );
            }
            else
            {
              if ( predecessor.m_finishSuccessors == null )
                predecessor.m_finishSuccessors = new ArrayList<>();
              predecessor.m_finishSuccessors.add( state );
            }
            state.m_incoming++;
          }
    }

    /***************************************** calculate *******************************************/
    private AllocationStore calculate()
    {
      // advance only between changes to task timing or available resource capacity
      for ( TaskState state : m_orderedTasks )
        if ( state.m_incoming == 0 )
          queueStart( state, false );

      long instant = m_events.isEmpty() ? m_lastInstant : m_events.peek().instant();
      try
      {
        while ( true )
        {
          processEvents( instant, false );
          if ( instant == m_lastInstant || m_events.isEmpty() && m_active.isEmpty() )
            break;

          long next = allocate( instant );
          next = findIntervalEnd( instant, next );
          commitInterval( instant, next );
          m_provisionalStarts.clear();
          instant = next;
        }
      }
      catch ( TaskFailure failure )
      {
        // no part of a refused interval is published, including starts that relied on its work
        for ( TaskState state : m_provisionalStarts )
        {
          state.m_startValidated = false;
          state.m_timing = null;
          state.m_failure = null;
          state.m_workEnd = null;
          state.m_measuredResources = 0;
        }
      }

      for ( TaskState state : m_orderedTasks )
        finishPendingTask( state, instant );
      return m_builder == null ? AllocationStore.empty() : m_builder.build();
    }

    /**************************************** queueStart *******************************************/
    private void queueStart( TaskState state, boolean provisional )
    {
      // validate dependency bounds once all the required predecessor signals have arrived
      try
      {
        state.m_candidateStart = calculateTaskStart( state, m_limit );
        if ( state.m_candidateStart.toSerialMilliseconds() > m_lastInstant )
          throw new TaskFailure( "Task " + state.m_taskNumber + ": start is after calculation limit " + m_limit );
        m_events.add( new TimelineEvent( state.m_candidateStart.toSerialMilliseconds(), TimelineChange.START, state ) );
      }
      catch ( TaskFailure failure )
      {
        if ( provisional )
          m_provisionalStarts.add( state );
        state.m_failure = failure;
        setTiming( state, state.m_enteredStart, state.m_enteredFinish, null );
      }
      catch ( ArithmeticException failure )
      {
        if ( provisional )
          m_provisionalStarts.add( state );
        state.m_failure = new TaskFailure( "Task " + state.m_taskNumber + ": date exceeds the stored range", failure );
        setTiming( state, state.m_enteredStart, state.m_enteredFinish, null );
      }
    }

    /*************************************** processEvents ****************************************/
    private void processEvents( long instant, boolean provisional )
    {
      // apply due task events before allocating capacity at this instant
      while ( !m_events.isEmpty() && m_events.peek().instant() == instant )
      {
        TimelineEvent event = m_events.remove();
        TaskState state = event.task();
        switch ( event.change() )
        {
          case STOP_WORK -> stopWork( state, instant );
          case FINISH -> {
            if ( state.m_timelineAssignments != null )
              for ( NamedAssignment assignment : state.m_timelineAssignments )
              {
                TimelineResource resource = assignment.m_timelineResource;
                resource.m_held.remove( assignment );
                if ( resource.m_working.isEmpty() && resource.m_held.isEmpty() )
                  m_active.remove( resource );
              }
            releaseSuccessors( state.m_finishSuccessors, provisional );
          }
          case START -> activateTask( state, provisional );
        }
      }
    }

    /**************************************** activateTask *****************************************/
    private void activateTask( TaskState state, boolean provisional )
    {
      // positive ASAP work joins contention before its start can be validated
      if ( provisional )
        m_provisionalStarts.add( state );
      if ( state.m_workTargetMillis > 0 )
      {
        if ( state.m_timelineAssignments == null )
        {
          state.m_failure = new TaskFailure( "Task " + state.m_taskNumber + ": fixed work has no productive resource" );
          if ( state.m_enteredStart != null )
            confirmStart( state, state.m_enteredStart, provisional );
          else
            setTiming( state, null, null, null );
          return;
        }

        state.m_workTarget = new IntervalProgress.WorkTarget( state.m_workTargetMillis );
        if ( state.m_enteredStart != null )
          confirmStart( state, state.m_enteredStart, provisional );
        startWork( state );
        return;
      }

      DateTime start = state.m_candidateStart;
      confirmStart( state, start, provisional );
      DateTime normalFinish = state.m_enteredFinish;
      try
      {
        normalFinish = calculateNormalFinish( state, start, m_limit );
        state.m_workEnd = normalFinish;
        completeTask( state, normalFinish );
      }
      catch ( TaskFailure failure )
      {
        state.m_failure = failure;
        setTiming( state, start, normalFinish, null );
      }
      catch ( ArithmeticException failure )
      {
        state.m_failure = new TaskFailure( "Task " + state.m_taskNumber + ": date exceeds the stored range", failure );
        setTiming( state, start, normalFinish, null );
      }

      if ( state.m_workEnd != null && state.m_workEnd.toSerialMilliseconds() > start.toSerialMilliseconds() )
      {
        startWork( state );
        m_events.add( new TimelineEvent( state.m_workEnd.toSerialMilliseconds(), TimelineChange.STOP_WORK, state ) );
      }
      else if ( normalFinish != null )
        state.m_measuredResources = state.m_resourceSearches;
    }

    /**************************************** confirmStart *****************************************/
    private void confirmStart( TaskState state, DateTime start, boolean provisional )
    {
      // make the validated start available to SS successors
      state.m_startValidated = true;
      setTiming( state, start, null, null );
      releaseSuccessors( state.m_startSuccessors, provisional );
    }

    /************************************* releaseSuccessors ***************************************/
    private void releaseSuccessors( List<TaskState> successors, boolean provisional )
    {
      // admit successors as soon as every required predecessor boundary becomes available
      if ( successors != null )
        for ( TaskState successor : successors )
          if ( --successor.m_incoming == 0 )
            queueStart( successor, provisional );
    }

    /***************************************** startWork ******************************************/
    private void startWork( TaskState state )
    {
      // include the task in contention on each of its assigned resources
      if ( state.m_timelineAssignments != null )
        for ( NamedAssignment assignment : state.m_timelineAssignments )
        {
          TimelineResource resource = assignment.m_timelineResource;
          resource.m_working.add( assignment );
          m_active.add( resource );
        }
    }

    /****************************************** stopWork ******************************************/
    private void stopWork( TaskState state, long instant )
    {
      // preserve the preceding allocation through end rounding when the task held capacity
      state.m_measuredResources = state.m_resourceSearches;
      if ( state.m_timelineAssignments != null )
        for ( NamedAssignment assignment : state.m_timelineAssignments )
        {
          TimelineResource resource = assignment.m_timelineResource;
          resource.m_working.remove( assignment );
          DateTime finish = state.m_timing.getRoundedEnd();
          if ( assignment.m_allocation100 > 0 && ( finish == null || finish.toSerialMilliseconds() > instant ) )
            resource.m_held.add( assignment );
          if ( resource.m_working.isEmpty() && resource.m_held.isEmpty() )
            m_active.remove( resource );
        }
    }

    /**************************************** completeTask ****************************************/
    private void completeTask( TaskState state, DateTime normalFinish )
    {
      // retain normal completion and queue release only if rounded completion validates
      DateTime finish = null;
      try
      {
        finish = calculateRoundedFinish( state, normalFinish, m_limit );
        m_events.add( new TimelineEvent( finish.toSerialMilliseconds(), TimelineChange.FINISH, state ) );
      }
      catch ( TaskFailure failure )
      {
        state.m_failure = failure;
      }
      catch ( ArithmeticException failure )
      {
        state.m_failure = new TaskFailure( "Task " + state.m_taskNumber + ": date exceeds the stored range", failure );
      }
      setTiming( state, state.m_timing.getStart(), normalFinish, finish );
    }

    /****************************************** allocate *******************************************/
    private long allocate( long instant )
    {
      // confirm new ASAP work starts in waves as zero-lag SS successors join contention
      for ( var resource : m_active )
      {
        resource.updateAvailability( instant );
        resource.allocate( instant );
      }

      long protectionEnd = m_lastInstant;
      while ( true )
      {
        // leave tentative starts private until any newly eligible successors have had their turn
        m_startingTargets.clear();
        for ( var resource : m_active )
          for ( NamedAssignment assignment : resource.m_working )
          {
            TaskState state = assignment.m_task;
            if ( state.m_workTarget != null && !state.m_startValidated && assignment.m_allocation100 > 0 )
              m_startingTargets.add( state );
          }

        if ( m_startingTargets.isEmpty() )
          return protectionEnd;

        DateTime now = DateTime.ofSerialMilliseconds( instant );
        findUnlockingStarts( now );
        if ( m_unlockingTargets.isEmpty() )
        {
          confirmGrantedStarts( m_startingTargets, now );
          return protectionEnd;
        }

        // protect only grants that establish starts needed by successors entering this wave
        for ( TaskState state : m_unlockingTargets )
          for ( NamedAssignment assignment : state.m_timelineAssignments )
            if ( assignment.m_allocation100 > 0 )
              assignment.m_protectedStart = instant;
        confirmGrantedStarts( m_unlockingTargets, now );

        protectionEnd = instant + 1;
        processEvents( instant, true );
        for ( var resource : m_active )
        {
          resource.updateAvailability( instant );
          resource.allocate( instant );
        }
      }
    }

    /************************************** findUnlockingStarts ***********************************/
    private void findUnlockingStarts( DateTime now )
    {
      // test grants together so a successor waiting on several starts can enter the same wave
      m_unlockingTargets.clear();
      m_trialSuccessors.clear();
      for ( TaskState state : m_startingTargets )
        if ( state.m_startSuccessors != null )
          m_trialSuccessors.addAll( state.m_startSuccessors );

      long instant = now.toSerialMilliseconds();
      for ( TaskState successor : m_trialSuccessors )
      {
        try
        {
          if ( calculateTaskStart( successor, now, m_startingTargets ).toSerialMilliseconds() != instant )
            continue;
        }
        catch ( TaskFailure | ArithmeticException failure )
        {
          // still missing a bound, starts later, or has a conflict handled when its real bounds are known
          continue;
        }

        for ( Dependency dependency : successor.m_predecessors )
        {
          TaskState predecessor = m_statesByTask.get( dependency.task );
          if ( dependency.type == DependencyType.SS && m_startingTargets.contains( predecessor ) )
            m_unlockingTargets.add( predecessor );
        }
      }
    }

    /************************************* confirmGrantedStarts ***********************************/
    private void confirmGrantedStarts( Set<TaskState> states, DateTime now )
    {
      // publish granted starts provisionally until their first productive interval is admitted
      long instant = now.toSerialMilliseconds();
      for ( TaskState state : states )
      {
        m_provisionalStarts.add( state );
        DateTime start = state.m_candidateStart.toSerialMilliseconds() == instant ? state.m_candidateStart : now;
        confirmStart( state, start, true );
      }
    }

    /*************************************** findIntervalEnd **************************************/
    private long findIntervalEnd( long instant, long next )
    {
      // stop at the earliest external change or fixed-work completion on any resource
      if ( !m_events.isEmpty() )
        next = Math.min( next, m_events.peek().instant() );
      for ( var resource : m_active )
        next = Math.min( next, resource.m_nextBoundary );

      // sum allocated hundredths exactly across all resources contributing work
      for ( var resource : m_active )
        if ( resource.m_workingDay != null )
          for ( NamedAssignment assignment : resource.m_working )
            if ( assignment.m_task.m_workTarget != null && assignment.m_allocation100 > 0 )
            {
              TaskState state = assignment.m_task;
              if ( state.m_intervalRate100 == 0 )
                m_workingTargets.add( state );
              state.m_intervalRate100 += assignment.m_allocation100;
            }

      for ( TaskState state : m_workingTargets )
      {
        var completion = state.m_workTarget.findCompletion( next - instant, state.m_intervalRate100 );
        state.m_completion = Long.MAX_VALUE;
        state.m_fractionalCompletion = false;
        if ( completion != null )
        {
          next = instant + completion.offsetMillis();
          state.m_completion = next;
          state.m_fractionalCompletion = completion.fractional();
        }
      }
      return next;
    }

    /**************************************** commitInterval **************************************/
    private void commitInterval( long start, long end )
    {
      // admit every resource's measurements before changing any credits or remaining targets
      int rows = 0;
      for ( var resource : m_active )
        if ( resource.m_workingDay != null )
        {
          rows += resource.m_held.size();
          for ( NamedAssignment assignment : resource.m_working )
            if ( assignment.m_allocation100 > 0 )
            {
              rows += assignment.m_task.isClippedFinish( end ) && end - start > 1 ? 2 : 1;
            }
        }
      reserveIntervalWork( rows );

      // advance the target once, then use the same final productive fraction on every assignment
      for ( TaskState state : m_workingTargets )
      {
        state.m_finalWorkFraction = state.m_workTarget.commitInterval( end - start, state.m_intervalRate100,
            state.isClippedFinish( end ) );
        state.m_intervalRate100 = 0;
        if ( state.m_completion == end )
        {
          DateTime finish = DateTime.ofSerialMilliseconds( end );
          state.m_workEnd = finish;
          completeTask( state, finish );
          m_events.add( new TimelineEvent( end, TimelineChange.STOP_WORK, state ) );
        }
      }
      m_workingTargets.clear();

      for ( var resource : m_active )
      {
        DayType day = resource.m_workingDay;
        if ( day == null )
          continue;
        Resource physical = resource.m_resource.resource();
        for ( NamedAssignment assignment : resource.m_held )
          assignment.recordInterval( m_builder, physical, start, end, 0, day, true );
        for ( NamedAssignment assignment : resource.m_working )
        {
          if ( assignment.m_allocation100 == 0 )
            continue;

          TaskState state = assignment.m_task;
          if ( state.m_workTarget != null && state.m_finalWorkFraction != null )
            creditFixedWork( assignment, physical, day, start, end );
          else if ( state.isClippedFinish( end ) )
          {
            if ( start < end - 1 )
              assignment.recordInterval( m_builder, physical, start, end - 1, end - 1 - start, day, false );
            assignment.recordInterval( m_builder, physical, end - 1, end, state.m_finishFraction, day, false );
          }
          else
            assignment.recordInterval( m_builder, physical, start, end, end - start, day, false );
        }
      }
    }

    /**************************************** creditFixedWork *************************************/
    private void creditFixedWork( NamedAssignment assignment, Resource resource, DayType day, long start, long end )
    {
      // isolate the final credit and convert it using this resource's own day weight
      long lastMillis = end - 1;
      if ( start < lastMillis )
        assignment.recordInterval( m_builder, resource, start, lastMillis, lastMillis - start, day, false );

      double workMillis = assignment.m_task.m_finalWorkFraction.credit( assignment.m_allocation100 );
      double workDays = workMillis / day.getWorkingMillis() * ( day.getEquivalentDayHundredths() / 100.0 );
      assignment.recordCredit( m_builder, resource, lastMillis, end, workMillis, workDays, day, false, true );
    }

    /*************************************** finishPendingTask ************************************/
    private void finishPendingTask( TaskState state, long instant )
    {
      // explain unfinished work and blocked successors without inventing boundaries
      if ( state.m_failure != null || state.m_timing != null && state.m_timing.getEnd() != null )
        return;

      try
      {
        if ( !state.m_startValidated && state.m_predecessors != null )
          calculateTaskStart( state, m_limit );
        String missing = state.m_startValidated ? "work target was not reached" : "start was not reached";
        long expired = lastAvailabilityEnd( state, instant );
        String reason;
        if ( expired != Long.MIN_VALUE )
        {
          // every possible allocation has been measured, so an empty result is known zero work
          state.m_measuredResources = state.m_resourceSearches;
          reason = " before assigned resource availability ended on "
              + DateTime.ofSerialMilliseconds( expired - 1 ).getDate();
        }
        else if ( m_calculationLimitReason != null )
          reason = ": " + m_calculationLimitReason;
        else
          reason = " by calculation limit " + m_limit;
        state.m_failure = new TaskFailure( "Task " + state.m_taskNumber + ": " + missing + reason );
      }
      catch ( TaskFailure failure )
      {
        state.m_failure = failure;
      }
      catch ( ArithmeticException failure )
      {
        state.m_failure = new TaskFailure( "Task " + state.m_taskNumber + ": date exceeds the stored range", failure );
      }
      DateTime start = state.m_startValidated ? state.m_timing.getStart() : state.m_enteredStart;
      setTiming( state, start, state.m_enteredFinish, null );
    }

    /************************************* lastAvailabilityEnd ************************************/
    private long lastAvailabilityEnd( TaskState state, long instant )
    {
      // only report exhausted availability once every productive assignment has passed a finite end
      if ( state.m_workTarget == null )
        return Long.MIN_VALUE;

      long latest = Long.MIN_VALUE;
      for ( NamedAssignment assignment : state.m_timelineAssignments )
      {
        long end = assignment.m_timelineResource.m_resource.end();
        if ( end > instant || end == DateTime.MAX_VALUE.toSerialMilliseconds() )
          return Long.MIN_VALUE;
        latest = Math.max( latest, end );
      }
      return latest;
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
      if ( m_hasFixedWork )
        m_allocations = new SharedTimeline( m_limit ).calculate();
      else if ( m_quantities && !m_namedResources.isEmpty() )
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
    private final Task                    m_task;                   // original task identity
    private final int                     m_taskNumber;             // task number captured for this run
    private final int                     m_priority;               // priority captured for this run
    private Dependency[]                  m_predecessors;           // captured predecessor links in input order
    private int                           m_incoming;               // predecessors still awaiting graph processing
    private ArrayList<TaskState>          m_successors;             // tasks released by graph processing
    private TimeSpan                      m_duration;               // validated target for a duration task
    private DateTime                      m_candidateStart;         // earliest start after validated shared-timeline bounds
    private TimeSpan                      m_rounding;               // validated optional end rounding
    private DateTime                      m_enteredStart;           // fixed start, or null for ASAP
    private DateTime                      m_enteredFinish;          // fixed normal finish, or null for duration tasks
    private DateTime                      m_deadline;               // warning deadline captured for quantity staging
    private int                           m_resourceSearches;       // positive named assignments measured during staging
    private int                           m_measuredResources;      // assigned resource windows fully covered by the attempt
    private DateTime                      m_workEnd;                // normal finish or horizon known to precede it
    private double                        m_finishFraction   = 1.0; // productive fraction of the final represented millisecond
    private boolean                       m_startValidated;         // start satisfies this task's supported dependency bounds
    private long                          m_durationMillis;         // working-millisecond target, or -1 for another duration basis
    private TaskTiming                    m_timing;                 // staged dates, never applied by date calculation
    private TaskFailure                   m_failure;                // expected calculation failure or unavailable required bound
    private long                          m_workTargetMillis = -1;  // fixed work in resource-milliseconds, or -1 for other types
    private IntervalProgress.WorkTarget   m_workTarget;             // outstanding positive fixed work during calculation
    private long                          m_intervalRate100;        // combined allocation in hundredths for this interval
    private long                          m_completion;             // predicted fixed-work finish, or Long.MAX_VALUE if none
    private boolean                       m_fractionalCompletion;   // predicted finish has a partly productive millisecond
    private IntervalProgress.WorkFraction m_finalWorkFraction;      // committed fraction for the last millisecond
    private List<NamedAssignment>         m_timelineAssignments;    // positive assignments on the shared timeline
    private List<TaskState>               m_startSuccessors;        // successors waiting for this task's validated start
    private List<TaskState>               m_finishSuccessors;       // successors waiting for this task's validated rounded finish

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
      // measure fixed periods and fixed work in equivalent days and duration tasks in their target unit
      return m_workTargetMillis >= 0 || m_enteredFinish != null ? Unit.DAYS : m_duration.getUnit();
    }

    /*************************************** isClippedFinish **************************************/
    private boolean isClippedFinish( long end )
    {
      // identify the represented completion boundary where the last millisecond earns fractional credit
      if ( m_workTarget != null )
        return m_completion == end && m_fractionalCompletion;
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
    boolean hasFixedWork = false;
    for ( TaskState state : m_orderedTasks )
    {
      try
      {
        searches += prepareTask( state, measureAssignedWork );
        hasFixedWork |= state.m_workTargetMillis >= 0;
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
            // explicit assignment quantities were parsed from integer hundredths
            int cap = assignment.allAvailable() ? named.capacity100()
                : Math.min( named.capacity100(), (int) Math.round( assignment.quantity() * 100 ) );
            if ( cap > 0 )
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
    m_hasFixedWork = hasFixedWork;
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
    boolean fixedWork = type.hasFixedWork();
    if ( fixedWork ? !measureAssignedWork
        : type != TaskType.ASAP_FIXED_DURATION && type != TaskType.START_ON_DURATION && type != TaskType.FIXED_PERIOD )
      throw new IllegalArgumentException(
          "Only ASAP-duration, Start-on-duration and Fixed period tasks are supported in date calculation" );
    if ( task.getValue( Task.FIELD.Resources.ordinal() ) != null )
    {
      if ( !measureAssignedWork )
        throw new IllegalArgumentException( "Resource assignments are not supported in date calculation" );
      if ( type == TaskType.FIXED_PERIOD )
        throw new IllegalArgumentException( "Resource assignments are not supported for Fixed period tasks" );
    }
    if ( task.getPriority() < 0 || task.getPriority() > 999 )
      throw new IllegalArgumentException( "Priority must be between 0 and 999" );

    // only duration targets may need a calendar search to establish the normal finish
    int searches = 0;
    if ( fixedWork )
    {
      TimeSpan work = TimeSpan.parse( task.getValue( Task.FIELD.Work.ordinal() ) );
      if ( work == null )
        throw new IllegalArgumentException( "Work is required" );
      state.m_workTargetMillis = IntervalProgress.toTargetMillis( work );
    }
    else if ( type != TaskType.FIXED_PERIOD )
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
    int available = resource.getAvailableHundredths();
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

    setTiming( state, start, normalFinish, finish );
  }

  /******************************************* setTiming ******************************************/
  private static void setTiming( TaskState state, DateTime start, DateTime normalFinish, DateTime finish )
  {
    // retain the available boundaries and explain missing or invalid dates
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
    // measure each independent resource and finalise all interval rows once
    var builder = createAllocationBuilder();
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

  /************************************* createAllocationBuilder *********************************/
  private AllocationStore.Builder createAllocationBuilder()
  {
    // capture plan order for both allocation participant tables
    List<Task> tasks = m_orderedTasks.stream().filter( state -> state.m_resourceSearches > 0 )
        .sorted( Comparator.comparingInt( state -> state.m_taskNumber ) ).map( state -> state.m_task ).toList();
    var resources = new ArrayList<Resource>( m_namedResources.size() + 1 );
    resources.add( m_unassigned );
    for ( NamedResource resource : m_namedResources )
      resources.add( resource.resource() );

    return new AllocationStore.Builder( tasks, resources );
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
            if ( workingAtEnd && assignment.m_allocation100 > 0 )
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
    int remaining = resource.capacity100();
    int occupied = held.size();
    for ( NamedAssignment assignment : held )
      remaining -= Math.min( remaining, assignment.m_allocation100 );
    for ( NamedAssignment assignment : working )
    {
      assignment.m_allocation100 = Math.min( remaining, assignment.m_cap100 );
      if ( assignment.m_allocation100 > 0 )
        occupied++;
      remaining -= assignment.m_allocation100;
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
              if ( assignment.m_allocation100 == 0 )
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
          if ( assignment.m_allocation100 == 0 )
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
    // evaluate the start using only validated predecessor boundaries
    return calculateTaskStart( state, limit, Set.of() );
  }

  /************************************* calculateTaskStart **************************************/
  private DateTime calculateTaskStart( TaskState state, DateTime limit, Set<TaskState> trialStartsAtLimit )
  {
    // optionally test provisional starts at the current boundary without releasing dependency signals
    long limitMillis = limit.toSerialMilliseconds();
    DateTime candidate = state.m_enteredStart == null ? m_planStart : state.m_enteredStart;
    if ( state.m_predecessors == null )
      return candidate;

    for ( Dependency dependency : state.m_predecessors )
    {
      TaskState predecessor = m_statesByTask.get( dependency.task );
      TaskTiming timing = predecessor.m_timing;
      DateTime start = timing == null ? null : timing.getStart();
      DateTime finish = timing == null ? null : timing.getRoundedEnd();
      if ( dependency.type == DependencyType.SS )
      {
        // an entered start may be invalid; later duration or rounding failures leave a validated start usable
        if ( trialStartsAtLimit.contains( predecessor ) )
          start = limit;
        else if ( !predecessor.m_startValidated )
          throw new TaskFailure( "Task " + state.m_taskNumber + ": predecessor start not validated for SS on task "
              + predecessor.m_taskNumber );
      }
      else
      {
        // FS needs scheduled F; a known start or normal finish cannot replace a missing rounded finish
        if ( finish == null )
          throw new TaskFailure( "Task " + state.m_taskNumber + ": predecessor rounded end unavailable for FS on task "
              + predecessor.m_taskNumber );
      }
      // a future predecessor boundary cannot meet this limit because supported lags are nonnegative
      DateTime boundary = dependency.type == DependencyType.SS ? start : finish;
      DateTime bound = null;
      if ( boundary.toSerialMilliseconds() <= limitMillis )
        bound = DependencyBounds.calculateRequiredDate( dependency, start, finish, m_calendar, limit );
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
    if ( state.m_workTargetMillis == 0 )
      return start;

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
